package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable

/** A saved user policy. Tool arguments cannot lower this setting. */
@Serializable
enum class SearchSafeSearch { OFF, MODERATE, STRICT }
