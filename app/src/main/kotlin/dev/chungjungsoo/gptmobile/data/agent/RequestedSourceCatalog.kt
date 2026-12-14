package dev.chungjungsoo.gptmobile.data.agent

/** Only an explicit selected connection/operation earns a bounded eager schema lookup. */
internal fun explicitlyRequestedCatalog(task: String, connectionName: String, presetId: String?, toolNames: Set<String>): Boolean {
    val intent = SourceAcquisitionIntent.from(task)
    if (!intent.required || Regex("(?iu)\\b(?:do not|don't|never|avoid)\\s+(?:use\\s+)?" + Regex.escape(connectionName) + "\\b").containsMatchIn(task)) return false
    val labels = listOfNotNull(connectionName, presetId).map(String::trim).filter { it.length >= 3 } + toolNames.filter { it.length >= 3 && it != "*" && '_' in it }
    return labels.any { label -> Regex("(?iu)(?<![\\p{L}\\p{N}_])" + Regex.escape(label) + "(?![\\p{L}\\p{N}_])").containsMatchIn(task) }
}
