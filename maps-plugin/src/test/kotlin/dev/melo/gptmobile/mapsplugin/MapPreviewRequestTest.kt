package dev.melo.gptmobile.mapsplugin

import dev.melo.gptmobile.plugin.MapPreviewRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapPreviewRequestTest {
    @Test
    fun roundTripKeepsOriginAndPlaceLabelsInOrder() {
        val origin = MapPreviewRequest.Pin(43.7, -79.4, "Origin")
        val place = MapPreviewRequest.Pin(43.8, -79.5, "Park")
        val request = MapPreviewRequest("Nearby parks", origin, listOf(place))
        assertEquals(request, MapPreviewRequest.decode(request.title, true, request.coordinates(), request.labels()))
        val withoutOrigin = MapPreviewRequest(request.title, null, listOf(place))
        assertEquals(withoutOrigin, MapPreviewRequest.decode(request.title, false, withoutOrigin.coordinates(), withoutOrigin.labels()))
    }

    @Test
    fun rejectsMalformedAndOversizedRequests() {
        assertNull(MapPreviewRequest.decode("Map", false, doubleArrayOf(), emptyArray()))
        assertNull(MapPreviewRequest.decode("Map", true, doubleArrayOf(5.0), arrayOf("Origin")))
        assertNull(MapPreviewRequest.decode("Map", false, doubleArrayOf(Double.NaN, 0.0), arrayOf("Point")))
        assertNull(MapPreviewRequest.decode("Map", false, doubleArrayOf(0.0, 181.0), arrayOf("Point")))
        assertNull(MapPreviewRequest.decode("Map", false, DoubleArray(26), Array(13) { "Point" }))
        assertNull(MapPreviewRequest.decode("Map", true, doubleArrayOf(0.0, 0.0), arrayOf("x".repeat(121))))
    }
}
