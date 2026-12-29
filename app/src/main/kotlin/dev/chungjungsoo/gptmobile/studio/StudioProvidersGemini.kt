package dev.chungjungsoo.gptmobile.studio

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal fun geminiImagePayload(request: StudioRequest, inputs: StudioInputs) = buildJsonObject {
    put("model", request.model.id)
    // Reference pixels are supplied explicitly on each edit. No retained cloud conversation is required.
    put("store", false)
    putJsonArray("input") {
        inputs.images.forEach { image ->
            add(
                buildJsonObject {
                    put("type", "image")
                    put("mime_type", "image/png")
                    put("data", image)
                }
            )
        }
        add(
            buildJsonObject {
                put("type", "text")
                put("text", request.prompt)
            }
        )
    }
    putJsonObject("response_format") {
        put("type", "image")
        put("mime_type", "image/png")
        if (request.ratio.isNotBlank()) put("aspect_ratio", request.ratio)
        if (request.resolution.isNotBlank() && request.model.resolutions.size > 1) put("image_size", request.resolution)
        if (request.operation == StudioOperation.REMOVE_BACKGROUND && request.model.id == "gemini-nano-banana-3") put("background", "transparent")
    }
}

internal fun geminiImageOutput(result: JsonObject, model: String): StudioOutput {
    check(result.textAt("status") == "completed" && (result["error"] ?: JsonNull) == JsonNull) { "Gemini could not complete this image." }
    val part = result.listAt("steps").asSequence()
        .filter { it.textAt("type") == "model_output" }
        .flatMap { it.listAt("content") }
        .firstOrNull { it.textAt("type") == "image" && it.textAt("mime_type") in setOf("image/png", "image/jpeg", "image/webp") }
        ?: error("Gemini returned no image. Try a different description.")
    return StudioOutput(
        studioB64(requireNotNull(part.textAt("data"))),
        StudioReceipt(result.textAt("model")?.take(120) ?: "$model (requested)", "Google Gemini")
    )
}
