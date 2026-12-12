package dev.chungjungsoo.gptmobile.data.agent

import java.util.Locale

/** Name selection within a current authorized inventory; never capability or account equivalence. */
internal object AuthorizedToolNames {
    data class Resolution(val name: String?, val alternatives: List<String>) {
        val ambiguous: Boolean get() = name == null && alternatives.size > 1
    }

    fun resolve(requested: String, authorized: Collection<String>): Resolution {
        if (requested in authorized) return Resolution(requested, emptyList())
        val spelling = authorized.filter { it.equals(requested, ignoreCase = true) }.distinct().sorted()
        if (spelling.isNotEmpty()) return selected(spelling)
        val base = requested.substringBefore("__")
        val canonical = when (base.lowercase(Locale.ROOT)) {
            "github_pull_request" -> "github_pr"
            else -> base
        }
        // An explicit connection suffix cannot migrate to another account merely
        // because only one differently scoped facade is currently available.
        if ("__" in requested) {
            val exactAlias = canonical + "__" + requested.substringAfter("__")
            return selected(authorized.filter { it.equals(exactAlias, ignoreCase = true) }.distinct().sorted())
        }
        return selected(
            authorized.filter { it.equals(canonical, ignoreCase = true) || it.startsWith(canonical + "__", ignoreCase = true) }
                .distinct().sorted()
        )
    }

    private fun selected(names: List<String>): Resolution = Resolution(names.singleOrNull(), if (names.size > 1) names else emptyList())
}
