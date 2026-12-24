package dev.chungjungsoo.gptmobile.util

import kotlinx.serialization.json.Json

/** Reads saved records that a newer version may have extended. Building a [Json] per call rebuilds its serializer cache. */
internal val LenientJson = Json { ignoreUnknownKeys = true }
