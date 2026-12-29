package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36], manifest = Config.NONE)
class LegacySvgRasterTest {
    @Test fun boundedLocalPrimitivesAndLabels() {
        val xml = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1600 800">
            <rect x="2" y="2" width="1596" height="796" fill="#fff"/>
            <line x1="0" y1="300" x2="900" y2="300" stroke="#456" stroke-width="5"/>
            <circle cx="800" cy="400" r="100" fill="#00ccff"/>
            <polygon points="12,40 50,70 100,20" fill="black"/>
            <text x="800" y="600" font-size="24" text-anchor="middle" font-weight="bold">R &amp; D</text>
            </svg>"""
        val bitmap = requireNotNull(LegacySvgRaster.render(xml))
        assertEquals(896, bitmap.width)
        assertEquals(448, bitmap.height)
        bitmap.recycle()
    }

    @Test fun blockedContentIsRejectedInsteadOfInvokingAnotherRenderer() {
        val invalid = listOf(
            "<script/>", "<animate/>", "<foreignObject/>", "<style/>", "<image href='file:///x'/>",
            "<rect onclick='go()'/>", "<rect fill='url(https://example.org)'/>", "<rect x='NaN'/>",
            "<!DOCTYPE svg>", "<rect/>".repeat(193), "<text>" + "x".repeat(2048) + "</text>", "<text>"
        )
        for (body in invalid) assertNull(LegacySvgRaster.render("<svg width='64' height='64'>$body</svg>"))
        assertNull(LegacySvgRaster.render("<svg width='100000' height='1'><rect/></svg>"))
    }
}
