package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.github.GitHubChatProgress
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class GatewayPublicPreviewParityTest {
    @Test fun desktopAndAndroidUseTheSamePublicPreviewContract() {
        val fixturePath = "gateway/desktop/native/tests/public-preview-v1.json"
        val root = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .first { File(it, fixturePath).isFile }
        val fixture = Json.parseToJsonElement(File(root, fixturePath).readText()).jsonObject
        val motion = fixture.getValue("motion").jsonObject
        fun expected(key: String) = motion.getValue(key).jsonPrimitive.int
        // The desktop window keeps its own row motion. The phone's task rows follow the Adaptive
        // Preview Engine timings in PreviewTaskMotionTest; the pinned header still shares this pan.
        // The desktop also keeps its own reading pace. The phone follows text as it arrives.
        assertEquals(expected("active_accent_ms"), GITHUB_PROGRESS_PAN_MILLIS)
        assertEquals(expected("entry_ms"), GITHUB_ACTIVITY_FADE_MILLIS)
        assertEquals(expected("refresh_ms"), GITHUB_ACTIVITY_REFRESH_FADE_MILLIS)
        assertEquals(expected("change_interval_ms").toLong(), GitHubChatProgress.PREVIEW_INTERVAL_MS)
        assertEquals(expected("first_finding_ms").toLong(), GitHubChatProgress.summaryInterval(false))
        assertEquals(expected("later_finding_ms").toLong(), GitHubChatProgress.summaryInterval(true))
    }
}
