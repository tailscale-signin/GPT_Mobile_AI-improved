package dev.chungjungsoo.gptmobile.data.model

/** Names and reply assignments share one edit. Keep the original backup keys and selection markers. */
data class FavoriteFolders(
    val names: List<String> = defaults,
    val selected: String = ALL,
    val assignments: Map<Int, String> = emptyMap()
) {
    fun storedGroups(): List<String> = names.filterNot { it == ALL } + INITIALIZED + (SELECTED + selected)

    fun select(name: String): FavoriteFolders {
        require(name in names)
        return copy(selected = name)
    }

    fun create(name: String, messageId: Int? = null): FavoriteFolders {
        val folder = name.trim()
        require(validName(folder, names))
        val created = copy(names = names + folder, selected = folder)
        return if (messageId == null) created else created.assign(messageId, folder)
    }

    fun assign(messageId: Int, name: String?): FavoriteFolders {
        require(messageId > 0 && (name == null || name != ALL && name in names))
        return copy(assignments = if (name == null) assignments - messageId else assignments + (messageId to name))
    }

    fun rename(name: String, replacement: String): FavoriteFolders {
        val next = replacement.trim()
        require(name != ALL && name in names && validName(next, names, name))
        return FavoriteFolders(
            names.map { if (it == name) next else it },
            if (selected == name) next else selected,
            assignments.mapValues { (_, folder) -> if (folder == name) next else folder }
        )
    }

    fun remove(name: String): FavoriteFolders {
        require(name != ALL && name in names)
        return FavoriteFolders(names - name, if (selected == name) ALL else selected, assignments.filterValues { it != name })
    }

    companion object {
        const val ALL = "All"
        val defaults = listOf(ALL, "Starred", "Work", "Personal")
        private const val INITIALIZED = "__favorite_groups_initialized__"
        private const val SELECTED = "__selected_favorite_group__:"

        fun validName(input: String, existing: List<String>, original: String? = null): Boolean {
            val name = input.trim()
            return name.isNotEmpty() &&
                name != original &&
                name != INITIALIZED &&
                !name.startsWith(SELECTED) &&
                existing.none { it != original && it.equals(name, ignoreCase = true) }
        }

        fun fromStored(groups: List<String>, assignments: Map<Int, String> = emptyMap()): FavoriteFolders {
            val names = if (groups.isEmpty()) defaults else (listOf(ALL) + groups.filterNot { it == INITIALIZED || it.startsWith(SELECTED) }).distinct()
            val selected = groups.firstOrNull { it.startsWith(SELECTED) }?.removePrefix(SELECTED)?.takeIf { it in names } ?: ALL
            return FavoriteFolders(names, selected, assignments)
        }
    }
}
