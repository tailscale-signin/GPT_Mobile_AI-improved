package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class GitHubDesignFeature(
    val id: String,
    val title: String,
    val description: String = "",
    val category: String = "Features",
    val recommended: Boolean = false,
    val mandatory: Boolean = false,
    val priority: String = "medium",
    val complexity: String = "medium",
    val dependencies: List<String> = emptyList(),
    val conflicts: List<String> = emptyList(),
    val alternativeGroup: String? = null,
    val acceptance: List<String> = emptyList(),
    val paths: List<String> = emptyList(),
    val issues: List<String> = emptyList()
)

@Serializable
data class GitHubDesign(
    val id: String,
    val title: String,
    val revision: Int = 1,
    val features: List<GitHubDesignFeature>
)

@Serializable
data class GitHubDesignPreferences(val enabled: Boolean = false, val choices: Map<String, Boolean> = emptyMap())

@Serializable
data class GitHubDesignSelection(
    val design: GitHubDesign,
    val selected: Set<String>,
    val undo: List<Set<String>> = emptyList(),
    val redo: List<Set<String>> = emptyList(),
    val submitted: Set<String> = emptySet(),
    val learnPreferences: Boolean = false,
    val previous: List<GitHubDesign> = emptyList()
)

/** The model supplies proposals only. Selection never grants repository permissions. */
object GitHubDesignChecklist {
    private val json = Json { ignoreUnknownKeys = true }
    private val fence = Regex("(?m)^```github-design[ \\t]*\\r?\\n([\\s\\S]*?)^```[ \\t]*(?:\\r?\\n|$)")
    private val idPattern = Regex("[A-Za-z0-9_-]{1,64}")
    private val designIntent = Regex("(?i)^(?:please\\s+|(?:can|could|would) you\\s+)?(?:design|redesign|propose|plan|architect|improve|diagnose|compare|create (?:a |an )?(?:design|plan)|suggest|choose between|select between|change (?:the )?design|revise|extend|add \\d+ more|make (?:it|the design) more advanced)\\b")
    private val executeIntent = Regex("(?i)^(?:please\\s+)?(?:implement|apply|build|fix all|continue|resume)\\b|\\b(?:and|then)\\s+(?:implement|apply|fix)\\b")

    fun instruction(request: String): String {
        if (!designIntent.containsMatchIn(request) || executeIntent.containsMatchIn(request)) return ""
        return """
            For a GitHub design or multiple independent decisions, inspect relevant repository evidence when available.
            Include one fenced github-design block containing valid JSON with id, title, revision and features.
            Each feature has id, title, description, category, recommended, mandatory, priority, complexity,
            dependencies (feature IDs), conflicts (IDs), optional alternativeGroup, acceptance (criteria),
            paths (observed repository paths), and issues (observed issue references). Keep IDs stable when revising a design, increment revision,
            preserve prior choices and identify alternatives. Recommend feasible options, identify existing work
            and uncertainty. Do not perform implementation for a design-only request. For explicit implementation
            requests use the existing workflow and respect the user's selections. Example structure:
            {"id":"dashboard","title":"Dashboard","revision":1,"features":[{"id":"history","title":"History","recommended":true,"acceptance":["History displays recorded samples"]}]}
        """.trimIndent()
    }

    fun parse(text: String): GitHubDesign? {
        val block = fence.find(text)?.groupValues?.getOrNull(1) ?: return null
        if (block.length > 256_000) return null
        val design = runCatching { json.decodeFromString<GitHubDesign>(block) }.getOrNull() ?: return null
        if (!idPattern.matches(design.id) ||
            design.title.isBlank() ||
            design.revision < 1 ||
            design.features.isEmpty() ||
            design.features.size > 500
        ) {
            return null
        }
        val ids = design.features.map { it.id }.toSet()
        if (ids.size != design.features.size ||
            design.features.any {
                !idPattern.matches(it.id) ||
                    it.title.isBlank() ||
                    it.dependencies.any { dep -> dep !in ids || dep == it.id } ||
                    it.conflicts.any { conflict -> conflict !in ids || conflict == it.id }
            }
        ) {
            return null
        }
        val mandatory = design.features.filter { it.mandatory }.map { it.id }
        if (!compatible(design, mandatory).containsAll(mandatory)) return null
        return design
    }

    fun visibleText(text: String): String = if (parse(text) != null) fence.replaceFirst(text, "").trim() else text

    fun initial(design: GitHubDesign): GitHubDesignSelection {
        val empty = GitHubDesignSelection(design, emptySet())
        val mandatory = design.features.filter { it.mandatory }.map { it.id }
        val recommended = design.features.filter { it.recommended }.map { it.id }
        return empty.copy(selected = compatible(design, mandatory + recommended))
    }

    /** Stable ordering resolves competing recommendations without selecting conflicting alternatives. */
    fun compatible(design: GitHubDesign, requested: Iterable<String>): Set<String> {
        val byId = design.features.associateBy { it.id }
        val selected = linkedSetOf<String>()
        fun closure(id: String, visiting: MutableSet<String>, result: MutableSet<String>): Boolean {
            if (id in result) return true
            val feature = byId[id] ?: return false
            if (!visiting.add(id)) return false
            for (dep in feature.dependencies) if (!closure(dep, visiting, result)) return false
            visiting.remove(id)
            result.add(id)
            return true
        }
        for (id in requested) {
            val additions = linkedSetOf<String>()
            if (!closure(id, mutableSetOf(), additions)) continue
            val combined = selected + additions
            if (combined.any { key -> byId.getValue(key).conflicts.any { it in combined } }) continue
            val groups = combined.mapNotNull { byId.getValue(it).alternativeGroup?.takeIf(String::isNotBlank) }
            if (groups.distinct().size != groups.size) continue
            selected.addAll(additions)
        }
        return selected
    }

    fun change(state: GitHubDesignSelection, requested: Iterable<String>): GitHubDesignSelection {
        val mandatory = state.design.features.filter { it.mandatory }.map { it.id }
        val selected = compatible(state.design, mandatory + requested)
        if (selected == state.selected) return state
        return state.copy(selected = selected, undo = (state.undo + listOf(state.selected)).takeLast(30), redo = emptyList())
    }

    fun toggle(state: GitHubDesignSelection, id: String): GitHubDesignSelection {
        val feature = state.design.features.firstOrNull { it.id == id } ?: return state
        if (feature.mandatory) return state
        if (id !in state.selected) {
            // A newly chosen alternative replaces the previous alternative when possible.
            val remaining = state.selected.filterNot { selected ->
                val other = state.design.features.first { it.id == selected }
                selected in feature.conflicts ||
                    id in other.conflicts ||
                    (!feature.alternativeGroup.isNullOrBlank() && feature.alternativeGroup == other.alternativeGroup)
            }
            val candidate = change(state, listOf(id) + remaining)
            return if (id in candidate.selected) candidate else state
        }
        val removed = mutableSetOf(id)
        do {
            val size = removed.size
            state.design.features.filter { it.id in state.selected && it.dependencies.any(removed::contains) }.forEach { removed.add(it.id) }
        } while (removed.size != size)
        if (state.design.features.any { it.mandatory && it.id in removed }) return state
        return change(state, state.selected - removed)
    }

    fun undo(state: GitHubDesignSelection): GitHubDesignSelection {
        val last = state.undo.lastOrNull() ?: return state
        return state.copy(selected = last, undo = state.undo.dropLast(1), redo = (state.redo + listOf(state.selected)).takeLast(30))
    }

    fun redo(state: GitHubDesignSelection): GitHubDesignSelection {
        val last = state.redo.lastOrNull() ?: return state
        return state.copy(selected = last, redo = state.redo.dropLast(1), undo = (state.undo + listOf(state.selected)).takeLast(30))
    }

    fun revise(state: GitHubDesignSelection, design: GitHubDesign): GitHubDesignSelection {
        if (state.design.id != design.id || design.revision <= state.design.revision) return state
        val oldIds = state.design.features.map { it.id }.toSet()
        val additions = design.features.filter { it.id !in oldIds && it.recommended }.map { it.id }
        val custom = state.design.features.filter { it.category == "Custom" && design.features.none { next -> next.id == it.id } }
        val merged = design.copy(features = design.features + custom)
        val mandatory = merged.features.filter { it.mandatory }.map { it.id }
        return GitHubDesignSelection(
            merged,
            compatible(merged, mandatory + state.selected + additions),
            submitted = state.submitted.intersect(merged.features.map { it.id }.toSet()),
            learnPreferences = state.learnPreferences,
            previous = (state.previous + state.design).takeLast(10)
        )
    }

    fun applyPreferences(design: GitHubDesign, preferences: GitHubDesignPreferences): GitHubDesignSelection {
        val initial = initial(design)
        if (!preferences.enabled) return initial
        val preferred = design.features.filter { feature ->
            preferences.choices["${design.id}:${feature.id}"] ?: feature.recommended
        }.map { it.id }
        return initial.copy(selected = compatible(design, design.features.filter { it.mandatory }.map { it.id } + preferred), learnPreferences = true)
    }

    fun encodePreferences(value: GitHubDesignPreferences): String = json.encodeToString(value)

    fun decodePreferences(value: String): GitHubDesignPreferences =
        json.decodeFromString(value)

    fun encode(state: GitHubDesignSelection): String = json.encodeToString(state)

    fun decode(value: String): GitHubDesignSelection? = runCatching {
        json.decodeFromString<GitHubDesignSelection>(value)
    }.getOrNull()

    enum class Implementation { SELECTED, ALL }

    fun implementationCommand(text: String): Implementation? = when (text.trim().trimEnd('.', '!').lowercase()) {
        "implement selected" -> Implementation.SELECTED
        "implement everything", "implement all" -> Implementation.ALL
        else -> null
    }

    /** Recognize only unambiguous commands against an already loaded design. */
    fun selectionCommand(state: GitHubDesignSelection, text: String): GitHubDesignSelection? {
        val command = text.trim().trimEnd('.', '!').lowercase()
        return when {
            command in setOf("only recommended features", "select recommended", "recommended features only") ->
                change(state, state.design.features.filter { it.recommended }.map { it.id })
            command in setOf("select all features", "select all") ->
                change(state, state.design.features.map { it.id })
            command in setOf("clear selections", "deselect all") -> change(state, emptyList())
            else -> {
                val match = Regex("(remove|exclude|select) feature ([a-z0-9_-]+)").matchEntire(command) ?: return null
                val target = match.groupValues[2]
                val feature = target.toIntOrNull()?.let { state.design.features.getOrNull(it - 1) }
                    ?: state.design.features.firstOrNull { it.id.equals(target, ignoreCase = true) }
                    ?: return null
                val shouldSelect = match.groupValues[1] == "select"
                if ((feature.id in state.selected) == shouldSelect) state else toggle(state, feature.id)
            }
        }
    }

    fun implementationRequest(state: GitHubDesignSelection): String = buildString {
        append("Implement the selected GitHub design features in the latest active PR branch. Revalidate the branch and inspect affected code. ")
        append("Design: ").append(state.design.title).append(" (").append(state.design.id).append(" revision ").append(state.design.revision).append(").\n")
        state.selected.mapNotNull { id -> state.design.features.firstOrNull { it.id == id } }.forEach { feature ->
            append("- ").append(feature.id).append(": ").append(feature.title).append(" — ").append(feature.description)
            if (feature.acceptance.isNotEmpty()) append(" Acceptance: ").append(feature.acceptance.joinToString("; "))
            if (feature.paths.isNotEmpty()) append(" Paths to inspect: ").append(feature.paths.joinToString(", "))
            if (feature.issues.isNotEmpty()) append(" Issues: ").append(feature.issues.joinToString(", "))
            append('\n')
            GitHubDesignVerification.criteria(state.design, feature).forEach { append("- ").append(it).append('\n') }
        }
        append("Excluded optional features: ").append(state.design.features.filterNot { it.id in state.selected }.joinToString(", ") { it.id })
        append(". Respect exclusions. Preserve each Implement design criterion line verbatim as a required acceptance criterion. Use the existing workflow, verify each feature with observed tests, and report remaining work and evidence.")
    }
}
