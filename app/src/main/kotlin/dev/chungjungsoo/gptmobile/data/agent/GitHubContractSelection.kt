package dev.chungjungsoo.gptmobile.data.agent

/**
 * Select only from the caller's authorized inventory. Test exact action support before
 * preferring a compact schema. A backend suffix identifies a separate contract.
 */
internal fun <T> selectGitHubContracts(
    authorized: List<T>,
    initialNames: Set<String>,
    nameOf: (T) -> String,
    familyOf: (String) -> String?,
    eligible: (T) -> Boolean
): List<T> = authorized.filter(eligible).groupBy { definition ->
    val name = nameOf(definition)
    val family = familyOf(name)
    if (family == null) name else family + name.removePrefix(name.substringBefore("__"))
}.values.map { alternatives ->
    val planned = alternatives.filter { nameOf(it) in initialNames }.ifEmpty { alternatives }
    planned.firstOrNull { nameOf(it).substringBefore("__").endsWith("_inspect") } ?: planned.first()
}
