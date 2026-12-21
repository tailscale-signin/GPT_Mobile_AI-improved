package dev.chungjungsoo.gptmobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CompanionUpdatesTest {
    private fun release(
        tag: String,
        draft: Boolean = false,
        prerelease: Boolean = false,
        digest: String = "sha256:" + "a".repeat(64),
        bytes: Long = 123,
        assetName: String = "image-plugin.apk"
    ): JSONObject = JSONObject()
        .put("tag_name", tag)
        .put("draft", draft)
        .put("prerelease", prerelease)
        .put(
            "assets",
            JSONArray().put(
                JSONObject().put("name", assetName).put("size", bytes)
                    .put("state", "uploaded").put("digest", digest)
                    .put("browser_download_url", "https://example.com/foreign.apk")
            )
        )

    @Test
    fun selectsNewestVerifiedPublishedImageReleaseInNumericOrder() {
        val releases = JSONArray()
            .put(release("image-plugin-v1.9.0"))
            .put(release("image-plugin-v1.10.0"))
            .put(release("image-plugin-v2.0.0", draft = true))
            .put(release("image-plugin-v3.0.0", prerelease = true))
            .put(release("image-plugin-v4.0.0", digest = ""))
            .put(release("image-plugin-v5.0.0", bytes = Long.MAX_VALUE))
            .put(release("v9.0.0-modular"))
        val selected = checkNotNull(CompanionUpdates.select(releases, CompanionUpdates.Kind.IMAGE, "1.8.0"))
        assertEquals("1.10.0", selected.version)
        assertEquals("a".repeat(64), selected.sha256)
        assertEquals("github.com", selected.url.host)
        assertEquals("/tailscale-signin/GPT_Mobile_AI-improved/releases/download/image-plugin-v1.10.0/image-plugin.apk", selected.url.path)
    }

    @Test
    fun doesNotOfferEqualOrOlderVersionsOrGuessInvalidInstalledVersion() {
        val releases = JSONArray().put(release("image-plugin-v1.0.0"))
        assertNull(CompanionUpdates.select(releases, CompanionUpdates.Kind.IMAGE, "1.0.0"))
        assertNull(CompanionUpdates.select(releases, CompanionUpdates.Kind.IMAGE, "2.0.0"))
        assertNull(CompanionUpdates.select(releases, CompanionUpdates.Kind.IMAGE, "custom"))
        assertEquals("1.0.0", CompanionUpdates.select(releases, CompanionUpdates.Kind.IMAGE, null)?.version)
    }

    @Test
    fun discoversEachCompanionUsingItsOwnReleaseAndVersion() {
        val releases = JSONArray()
            .put(release("image-plugin-v9.0.0"))
            .put(release("document-plugin-v2.0.0", assetName = "document-plugin.apk"))
            .put(release("document-plugin-v3.0.0"))
        val document = checkNotNull(CompanionUpdates.select(releases, CompanionUpdates.Kind.DOCUMENT, "1.0.0"))
        assertEquals("2.0.0", document.version)
        assertEquals("/tailscale-signin/GPT_Mobile_AI-improved/releases/download/document-plugin-v2.0.0/document-plugin.apk", document.url.path)
    }
}
