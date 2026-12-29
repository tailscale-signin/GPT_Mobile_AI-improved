package dev.chungjungsoo.gptmobile.data.repository

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Run with crawler_intelligence_host.py --suite all --gateway-roundtrip. No remote service is used. */
class WebGatewayRoundTripTest {
    @Test fun androidRequestsAndGatewayEvidenceUseTheSameProtocol() = runBlocking {
        val process = ProcessBuilder(
            System.getProperty("gateway.python"),
            "-B",
            System.getProperty("gateway.bridge")
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            val output = process.inputStream.bufferedReader(Charsets.UTF_8)
            process.outputStream.bufferedWriter(Charsets.UTF_8).use { input ->
                WebSearchDeliveryTest().checkManagedGateway { request ->
                    input.write(request.toString())
                    input.newLine()
                    input.flush()
                    Json.parseToJsonElement(checkNotNull(output.readLine()) { "Gateway fixture stopped" }).jsonObject
                }
            }
            check(process.waitFor(10, TimeUnit.SECONDS)) { "Gateway fixture did not shut down" }
            assertEquals(0, process.exitValue())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
