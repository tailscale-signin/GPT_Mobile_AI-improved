package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

/** OCR is a one-shot review action. Never queue, save results, share a prompt or retry an upload. */
internal object StudioCloudOcr {

    class Profile(val source: FreeSource, val revision: String, val remaining: Int)

    fun eligible(source: FreeSource, settings: StudioDefaults, privateMode: Boolean) =
        !privateMode && source.analysis && settings.imageEnabled && settings.freeProviders && (!settings.freeOnly || !source.metered)

    private fun ensurePublic(privateMode: Boolean) {
        check(!privateMode && PrivacyModeStore.auditPolicySnapshot()?.enabled == false)
        PrivacyModeStore.requireUnprotectedTransport()
    }

    suspend fun profiles(context: Context, privateMode: Boolean): List<Profile> = withContext(Dispatchers.IO) {
        if (privateMode || PrivacyModeStore.auditPolicySnapshot()?.enabled != false || PrivacyModeStore.active()) return@withContext emptyList()
        val settings = StudioPreferences.read(context)
        freeSources.filter { eligible(it, settings, privateMode) }.mapNotNull { source ->
            val revision = FreeProfiles.revision(context, source.id) ?: return@mapNotNull null
            Profile(source, revision, FreeProfiles.usage(context, source).remaining(source))
        }
    }

    private fun jpeg(photo: Bitmap, limit: Int): ByteArray {
        require(photo.width in 1..1600 && photo.height in 1..1600)
        // Flatten transparency onto white and discard all metadata and the original filename.
        val page = Bitmap.createBitmap(photo.width, photo.height, Bitmap.Config.ARGB_8888)
        try {
            page.eraseColor(Color.WHITE)
            Canvas(page).drawBitmap(photo, null, android.graphics.Rect(0, 0, photo.width, photo.height), null)
            val buffer = ByteArrayOutputStream()
            for (quality in listOf(92, 82, 70, 55)) {
                buffer.reset()
                check(page.compress(Bitmap.CompressFormat.JPEG, quality, buffer))
                if (buffer.size() in 1..limit) return buffer.toByteArray()
            }
            error("Photo too large for this service.")
        } finally {
            page.recycle()
        }
    }

    suspend fun send(context: Context, privateMode: Boolean, selected: Profile, photo: Bitmap): String = withContext(Dispatchers.IO) {
        val source = selected.source
        suspend fun authorize() {
            currentCoroutineContext().ensureActive()
            check(source in freeSources && eligible(source, StudioPreferences.read(context), privateMode))
            check(FreeProfiles.revision(context, source.id) == selected.revision)
            ensurePublic(privateMode)
        }
        ensurePublic(privateMode)
        authorize()
        if (source.id == "azurevision") require(photo.width >= 50 && photo.height >= 50)
        val credentials = FreeProfiles.credential(context, source.id, selected.revision)
        val http = FreeTransport(source, credentials, ::authorize)
        val bytes = jpeg(photo, if (source.id == "ocrspace") 980_000 else 4_000_000)
        try {
            authorize()
            FreeProfiles.usage(context, source, reserve = 1)
            recognize(http, source.id, bytes)
        } finally {
            bytes.fill(0)
        }
    }

    internal suspend fun recognize(http: FreeHttp, provider: String, jpeg: ByteArray): String {
        val bytes = when (provider) {
            "ocrspace" -> {
                require(jpeg.size in 1..980_000)
                val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("OCREngine", "2")
                    .addFormDataPart("file", "photo.jpg", jpeg.toRequestBody("image/jpeg".toMediaType()))
                    .build()
                http.call("https://api.ocr.space/parse/image", body, mapOf("apikey" to http.key))
            }
            "azurevision" -> {
                val account = http.account.lowercase()
                require(account.matches(Regex("[a-z0-9][a-z0-9-]{0,61}[a-z0-9]")))
                http.call(
                    "https://$account.cognitiveservices.azure.com/computervision/imageanalysis:analyze?api-version=2024-02-01&features=read",
                    jpeg.toRequestBody("application/octet-stream".toMediaType()),
                    mapOf("Ocp-Apim-Subscription-Key" to http.key)
                )
            }
            "googlevision" -> {
                val body = buildJsonObject {
                    putJsonArray("requests") {
                        addJsonObject {
                            putJsonObject("image") { put("content", Base64.getEncoder().encodeToString(jpeg)) }
                            putJsonArray("features") { addJsonObject { put("type", "DOCUMENT_TEXT_DETECTION") } }
                        }
                    }
                }
                http.call("https://vision.googleapis.com/v1/images:annotate", body.vendorBody(), mapOf("X-Goog-Api-Key" to http.key))
            }
            else -> error("Unknown OCR service.")
        }
        require(bytes.size in 1..4_000_000)
        val root = studioDocument(bytes.decodeToString())
        check("error" !in root)
        val text = when (provider) {
            "ocrspace" -> {
                check(root.textAt("IsErroredOnProcessing") == "false" && root.intAt("OCRExitCode") == 1)
                checkNotNull(root.listAt("ParsedResults").single().textAt("ParsedText"))
            }
            "azurevision" -> {
                check("readResult" in root)
                root.objectAt("readResult").listAt("blocks").flatMap { it.listAt("lines") }
                    .joinToString("\n") { checkNotNull(it.textAt("text")) }
            }
            else -> {
                val result = root.listAt("responses").single()
                check("error" !in result)
                result.objectAt("fullTextAnnotation").textAt("text").orEmpty()
            }
        }
        require(text.length <= 65_536)
        return text.filter { it == '\n' || it == '\t' || !it.isISOControl() && it !in '\u202a'..'\u202e' && it !in '\u2066'..'\u2069' }.trim()
    }
}
