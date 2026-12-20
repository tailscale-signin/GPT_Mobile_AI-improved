package dev.chungjungsoo.gptmobile.llama

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LlamaLaunchSettingsTest {
    private val launch = LlamaLaunchSettings("auto", "1024", "1", "32768", true)

    @Test
    fun exportContainsOnlyTypedLaunchFields() {
        assertExport("""{"gpu_layers":"auto","fit_target":1024,"parallel":1,"kv_unified_per_slot":32768}""", launch)
        assertExport(
            """{"gpu_layers":0,"fit_target":[0,2048],"parallel":-1}""",
            launch.copy(gpuLayers = "0", fitTarget = "0, 2048", parallel = "-1", includePerSlot = false)
        )
        assertExport(
            """{"gpu_layers":"all","fit_target":256,"parallel":64,"kv_unified_per_slot":8192}""",
            launch.copy(gpuLayers = "ALL", fitTarget = "256", parallel = "64", perSlot = "8192")
        )
    }

    @Test
    fun malformedAndOverflowingValuesCannotBeExported() {
        val invalid = listOf(
            launch.copy(gpuLayers = "-1"),
            launch.copy(gpuLayers = "auto --host 0.0.0.0"),
            launch.copy(fitTarget = "1,"),
            launch.copy(fitTarget = "-1"),
            launch.copy(fitTarget = List(17) { "0" }.joinToString(",")),
            launch.copy(parallel = "0"),
            launch.copy(parallel = "65"),
            launch.copy(perSlot = "0"),
            launch.copy(perSlot = "2147483648"),
            launch.copy(parallel = "2", perSlot = "1073741824")
        )
        for (value in invalid) {
            assertNotNull(value.error)
            assertThrows(IllegalArgumentException::class.java) { value.export() }
        }
    }

    @Test
    fun ownerOverridesRoundTripWithoutAcceptingTextualNumbersOrAdditionalKeys() {
        for (settings in listOf(launch, launch.copy(gpuLayers = "0", fitTarget = "0,2048", parallel = "-1", includePerSlot = false))) {
            val value = settings.gatewayValue()
            assertEquals(value, LlamaLaunchSettings.fromGateway(value)?.gatewayValue())
        }
        val invalid = listOf(
            """{}""",
            """{"gpu_layers":"auto","fit_target":1024}""",
            """{"gpu_layers":"1","fit_target":1024,"parallel":1}""",
            """{"gpu_layers":"auto","fit_target":"512,1024","parallel":1}""",
            """{"gpu_layers":"auto","fit_target":[512,"1024"],"parallel":1}""",
            """{"gpu_layers":"auto","fit_target":[],"parallel":1}""",
            """{"gpu_layers":"auto","fit_target":1024,"parallel":1.0}""",
            """{"gpu_layers":"auto","fit_target":1024,"parallel":1,"kv_unified_per_slot":null}""",
            """{"gpu_layers":"auto","fit_target":1024,"parallel":1,"executable":"other"}""",
            """{"gpu_layers":"auto","fit_target":1024,"parallel":1,"reasoning_preserve":true}""",
            """{"gpu_layers":"auto","fit_target":1024,"parallel":2,"kv_unified_per_slot":1073741824}"""
        )
        for (raw in invalid) assertNull(raw, LlamaLaunchSettings.fromGateway(Json.parseToJsonElement(raw) as JsonObject))
    }

    private fun assertExport(expected: String, value: LlamaLaunchSettings) {
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(value.export()))
    }
}
