package dev.chungjungsoo.gptmobile.data.network.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayLongHistoryTest {
    private val snapshot = parseGatewayDashboard(dashboardFixture())

    private fun observation(at: Long, temperature: Double?, instance: String = snapshot.instanceId) =
        GatewayDashboardObservation(
            snapshot.copy(instanceId = instance, resources = GatewayDashboardResources(10.0, null, 0, cpuTemperature = temperature)),
            at
        )

    @Test fun hourlyHistoryIsBoundedAndKeepsMissingMeasurements() {
        var history = GatewayLongHistory()
        for (hour in 1..200) {
            history = history.append(observation(hour * 3_600_000L, 50.0))
            history = history.append(observation(hour * 3_600_000L + 5_000, if (hour == 200) null else 60.0))
        }
        val points = history.series.getValue(GatewayResourceMetric.CPU_TEMPERATURE)
        assertTrue(points.size <= 169)
        assertNull(points.last().percent)
        assertEquals(60.0, points.first().percent!!, 0.0)
    }

    @Test fun cachedSamplesAndRestartDoNotMixHistory() {
        val first = observation(5_000, 0.0)
        val history = GatewayLongHistory().append(first)
        assertEquals(history, history.append(first))
        val restarted = history.append(observation(10_000, 75.0, "b".repeat(32)))
        assertEquals(1, restarted.series.getValue(GatewayResourceMetric.CPU_TEMPERATURE).size)
        assertEquals(75.0, restarted.series.getValue(GatewayResourceMetric.CPU_TEMPERATURE).single().percent!!, 0.0)
    }
}
