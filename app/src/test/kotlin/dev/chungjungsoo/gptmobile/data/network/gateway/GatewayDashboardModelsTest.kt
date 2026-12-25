package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayDashboardModelsTest {
    @Test fun unavailableFlagsOverrideAnyPlaceholderValues() {
        val source = dashboardFixture()
        val snapshot = parseGatewayDashboard(JsonObject(source + ("availability" to JsonObject(emptyMap()))))
        assertNull(snapshot.outputTokens)
        assertNull(snapshot.tokensPerSecond)
        assertNull(snapshot.openJobs)
        assertNull(snapshot.devices)
        assertNull(snapshot.activities)
        assertNull(snapshot.activeWorkers)
        assertFalse(snapshot.historyAvailable)
    }

    @Test fun missingOrInvalidNumbersRemainUnknownWhileMeasuredZeroStaysZero() {
        val source = dashboardFixture()
        val usage = source["usage"] as JsonObject
        val snapshot = parseGatewayDashboard(JsonObject(source + ("usage" to JsonObject(usage + mapOf("outputTokens" to JsonPrimitive("0"), "tokensPerSecond" to JsonPrimitive(-1), "unmeasuredRounds" to JsonPrimitive(0))))))
        assertNull(snapshot.outputTokens)
        assertNull(snapshot.tokensPerSecond)
        assertEquals(0L, snapshot.unmeasuredRounds)
        assertEquals(2345L, snapshot.days.single().outputTokens)
    }

    @Test fun historyRowsCannotBeUsedToInventTheCompleteOpenJobCount() {
        val snapshot = parseGatewayDashboard(JsonObject(dashboardFixture() + ("openJobs" to JsonNull)))
        assertTrue(snapshot.activities.orEmpty().any { it.status == "running" })
        assertNull(snapshot.openJobs)
    }

    @Test fun malformedAvailableListsDoNotBecomeZeroDeviceObservations() {
        val snapshot = parseGatewayDashboard(JsonObject(dashboardFixture() + mapOf("devices" to JsonNull, "activities" to JsonNull, "jobs" to JsonNull, "engineering" to JsonNull)))
        assertNull(snapshot.devices)
        assertNull(snapshot.activities)
        assertFalse(snapshot.historyAvailable)
    }

    @Test fun boundedProjectionIgnoresPrivateUnknownFields() {
        val source = dashboardFixture()
        val one = (source["devices"] as JsonArray).single() as JsonObject
        val devices = JsonArray((1..160).map { JsonObject(one + mapOf("address" to JsonPrimitive("192.168.1.$it"), "prompt" to JsonPrimitive("private text"))) })
        val snapshot = parseGatewayDashboard(JsonObject(source + ("devices" to devices)))
        assertEquals(128, snapshot.devices?.size)
        assertFalse(snapshot.toString().contains("private text"))
    }

    @Test fun resourceMeasurementsRequireFreshInstallationScopeAndValidMemory() {
        val resources = JsonObject(
            mapOf(
                "schemaVersion" to JsonPrimitive(1),
                "scope" to JsonPrimitive("this_installation"),
                "sampleAgeMs" to JsonPrimitive(100),
                "processCpuPercent" to JsonPrimitive(200),
                "hostMemory" to JsonObject(mapOf("source" to JsonPrimitive("PROC_MEMINFO"), "totalBytes" to JsonPrimitive(100), "availableBytes" to JsonPrimitive(25)))
            )
        )
        fun parse(row: JsonObject) = parseGatewayDashboard(JsonObject(dashboardFixture() + ("resources" to row))).resources
        assertEquals(200.0, parse(resources)?.processCpuPercent)
        assertEquals(25L, parse(resources)?.hostMemory?.availableBytes)
        assertNull(parse(JsonObject(resources + ("scope" to JsonPrimitive("other_installation")))))
        assertNull(parse(JsonObject(resources + ("sampleAgeMs" to JsonPrimitive(20_000)))))
        assertNull(parse(JsonObject(resources + ("hostMemory" to JsonObject(mapOf("source" to JsonPrimitive("PROC_MEMINFO"), "totalBytes" to JsonPrimitive(100), "availableBytes" to JsonPrimitive(101))))))?.hostMemory)
        assertNull(parseGatewayDashboard(dashboardFixture()).resources)
    }

    @Test fun gpuMeasurementsRequireQualifiedSourceAndFreshDimensions() {
        val gpu = JsonObject(
            mapOf(
                "source" to JsonPrimitive("NVIDIA_SMI"),
                "totalBytes" to JsonPrimitive(100),
                "availableBytes" to JsonPrimitive(25),
                "utilizationPercent" to JsonPrimitive(42),
                "sampleAgeMs" to JsonPrimitive(100)
            )
        )
        fun parse(row: JsonObject): GatewayDashboardGpu? {
            val resources = JsonObject(
                mapOf("schemaVersion" to JsonPrimitive(1), "scope" to JsonPrimitive("this_installation"), "sampleAgeMs" to JsonPrimitive(0), "gpu" to row)
            )
            return parseGatewayDashboard(JsonObject(dashboardFixture() + ("resources" to resources))).resources?.gpu
        }
        assertEquals(42.0, parse(gpu)?.utilizationPercent)
        assertEquals(25L, parse(gpu)?.availableBytes)
        assertNull(parse(JsonObject(gpu + ("utilizationPercent" to JsonPrimitive(101))))?.utilizationPercent)
        assertNull(parse(JsonObject(gpu + ("source" to JsonPrimitive("HOST_RAM")))))
        assertNull(parse(JsonObject(gpu + ("availableBytes" to JsonPrimitive(101)))))
        assertNull(parse(JsonObject(gpu + ("sampleAgeMs" to JsonPrimitive(20_000)))))
    }

    @Test fun systemCpuRequiresRecognizedSourceAndBoundedPercentage() {
        fun parse(source: String, percent: Number): GatewayDashboardSystemCpu? {
            val resources = JsonObject(
                mapOf(
                    "schemaVersion" to JsonPrimitive(1),
                    "scope" to JsonPrimitive("this_installation"),
                    "sampleAgeMs" to JsonPrimitive(0),
                    "systemCpu" to JsonObject(mapOf("source" to JsonPrimitive(source), "utilizationPercent" to JsonPrimitive(percent)))
                )
            )
            return parseGatewayDashboard(JsonObject(dashboardFixture() + ("resources" to resources))).resources?.systemCpu
        }
        assertEquals(75.0, parse("PROC_STAT", 75)?.utilizationPercent)
        assertEquals(0.0, parse("WINDOWS_SYSTEM_TIMES", 0)?.utilizationPercent)
        assertNull(parse("PROC_STAT", 101))
        assertNull(parse("PROC_STAT", -1))
        assertNull(parse("PROCESS_CPU", 50))
    }

    @Test fun unsupportedIdentityOrScopeFailsClosed() {
        val source = dashboardFixture()
        listOf("schema" to JsonPrimitive("other"), "instanceId" to JsonPrimitive(""), "scope" to JsonPrimitive("all_accounts")).forEach { entry ->
            assertTrue(runCatching { parseGatewayDashboard(JsonObject(source + entry)) }.isFailure)
        }
    }
}
