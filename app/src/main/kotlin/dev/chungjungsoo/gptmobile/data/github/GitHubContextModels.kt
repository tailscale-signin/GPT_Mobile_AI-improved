package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.Serializable

@Serializable
enum class GitHubContextVariant { CURRENT, REFERENCE, TASK, SEMANTIC }

data class GitHubContextFile(val path: String, val blobSha: String, val size: Long = 0, val symbols: String = "", val references: String = "", val documentation: String = "", val declaredNames: List<String> = emptyList(), val rankingFields: kotlinx.serialization.json.JsonObject? = null)
data class GitHubContextSource(val path: String, val blobSha: String, val text: String, val cacheHit: Boolean = false)
