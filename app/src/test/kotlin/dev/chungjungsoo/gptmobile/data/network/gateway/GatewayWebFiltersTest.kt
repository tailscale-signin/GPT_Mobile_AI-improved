package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayWebFiltersTest {
    private val features = Json.parseToJsonElement(
        """{"web_filters_v1":true,"web_filter_routes_v1":[
            {"safeSearch":["STRICT","MODERATE"],"language":true,"languageValues":["fr-CA"],"region":true,"regionValues":["CA"],"maxCostMicrousd":80},
            {"safeSearch":["MODERATE"],"region":true,"language":true,"maxCostMicrousd":0}
        ]}"""
    ) as JsonObject

    @Test
    fun oldHostsKeepPlainSearchButNeverReceiveRestrictedSearches() {
        assertNull(GatewayWebFilters().negotiated(emptyMap()))
        for (filter in listOf(
            GatewayWebFilters(safeSearch = "STRICT"),
            GatewayWebFilters(includeDomains = listOf("example.org")),
            GatewayWebFilters(allowedLinks = emptyList()),
            GatewayWebFilters(maxCostMicrousd = 0),
            GatewayWebFilters(maxWorkers = 1),
            GatewayWebFilters(forceSearch = true),
            GatewayWebFilters(allowRead = false)
        )) {
            assertThrows(GatewayCapabilityDiscoveryException::class.java) { filter.negotiated(emptyMap()) }
            assertThrows(GatewayCapabilityDiscoveryException::class.java) {
                filter.negotiated(mapOf("web_filters_v1" to JsonPrimitive("true")))
            }
        }
    }

    @Test
    fun strictSearchNeedsOneApprovedRouteThatMeetsEveryCondition() {
        val chosen = GatewayWebFilters(
            safeSearch = "STRICT",
            language = "fr-CA",
            region = "CA",
            maxCostMicrousd = 80,
            forceSearch = true,
            queryOverride = "public terms",
            dateFrom = "2025-10-09"
        )
        val request = requireNotNull(chosen.negotiated(features))
        assertEquals(JsonPrimitive("public terms"), request["queryOverride"])
        assertEquals(JsonPrimitive(true), request["forceSearch"])
        assertEquals(JsonPrimitive(true), request["includeUndated"])
        assertFalse("public terms" in chosen.toString())
        for (filter in listOf(
            chosen.copy(language = "es"),
            chosen.copy(region = "US"),
            chosen.copy(maxCostMicrousd = 79),
            chosen.copy(queryOverride = " ")
        )) {
            val failure = assertThrows(GatewayCapabilityDiscoveryException::class.java) { filter.negotiated(features) }
            assertTrue(failure.message.orEmpty().contains("No query was sent."))
        }
    }

    @Test
    fun linksOnlyAndSeededReadsNeverForwardSearchTextOrForceDiscovery() {
        val selected = GatewayWebFilters(queryOverride = "private", forceSearch = true, allowedLinks = listOf("https://example.org/page"))
        val links = requireNotNull(selected.negotiated(features))
        assertEquals(JsonPrimitive(false), links["allowSearch"])
        assertTrue("allowedLinks" in links)
        assertFalse("private" in links.toString())
        assertFalse("forceSearch" in links)
        val seeded = requireNotNull(selected.copy(allowedLinks = null).negotiated(features, seeded = true))
        assertEquals(JsonPrimitive(false), seeded["allowSearch"])
        assertFalse("private" in seeded.toString())
    }
}
