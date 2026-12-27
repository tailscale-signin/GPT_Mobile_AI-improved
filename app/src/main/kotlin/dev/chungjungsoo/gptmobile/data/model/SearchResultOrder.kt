package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable

/** How to select general web results after grouping. Focused lookups still prioritize primary evidence. */
@Serializable
enum class SearchResultOrder { BALANCED, VARIED_HOSTS, NEWEST, PASSAGES }
