package dev.chungjungsoo.gptmobile.studio

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Public Gradio call API. No account token, photo upload, redirects or arbitrary prediction output hosts. */
internal suspend fun spaceImage(
    http: FreeHttp,
    request: StudioRequest,
    remoteId: String?,
    progress: suspend (StudioProgress) -> Unit
): StudioOutput {
    require(spaceEndpoint.matches(http.account) && request.references.isEmpty() && request.count == 1)
    val host = http.account.substringBefore('/') + ".hf.space"
    val url = "https://$host/gradio_api/call/" + http.account.substringAfter('/')
    val id = remoteId ?: run {
        val payload = buildJsonObject { put("data", JsonArray(listOf(JsonPrimitive(request.prompt)))) }
        http.call(url, payload.vendorBody()).vendorDocument().textAt("event_id").orEmpty()
    }
    require(studioJobId.matches(id)) { "The Space returned an invalid event ID." }
    progress(StudioProgress("Waiting for public Space", remoteId = id))
    val events = http.call("$url/$id").decodeToString()
    var complete = false
    for (line in events.lineSequence()) {
        if (line.startsWith("event:")) {
            val event = line.substringAfter(':').trim()
            check(event != "error") { "The Space could not run this prompt. Check the queue or allowance." }
            complete = event == "complete"
        } else if (complete && line.startsWith("data:")) {
            val outputs = Json.parseToJsonElement(line.substringAfter(':').trim()) as? JsonArray
            val result = outputs?.singleOrNull() as? JsonObject
            val link = result?.textAt("url")?.toHttpUrl() ?: error("Choose an endpoint returning one image file.")
            require(link.host == host && link.isHttps && link.port == 443 && link.encodedPath.startsWith("/gradio_api/file="))
            return checkedFreeImage(http.download(link.toString()), request)
        }
    }
    error("The public Space did not return a completed image.")
}
