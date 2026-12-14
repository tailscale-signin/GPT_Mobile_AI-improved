package dev.chungjungsoo.gptmobile.data.agent

/** Readiness intent only: recognizing a request never grants a tool or connection permission. */
internal data class SourceAcquisitionIntent(val search: Boolean, val crawl: Boolean, val diagnostics: Boolean, val requiresCrawler: Boolean = false) {
    val required: Boolean get() = search || crawl

    fun selfContainedDiagnostic(task: String): Boolean = diagnostics &&
        !Regex("(?iu)\\b(?:earlier|previous|above|these|those|that|same|again|continue|resume|supplied|attached)\\b").containsMatchIn(task)

    fun instruction(): String = if (!diagnostics) {
        ""
    } else {
        "The current request asks for search/crawler diagnostics. Anchor the answer to this request, not an earlier factual question. " +
            "Inspect the authorized capabilities and use bounded read-only probes where inputs and permissions allow. " +
            "A catalog lookup is readiness evidence, not a search or crawl test. A delivered explanation is not a completed test. " +
            "Report each requested capability as executed, failed, blocked, or not executed using this turn's actual tool receipts. " +
            "Do not claim all tests passed, independent verification, or exhaustive coverage from a single successful probe. " +
            "If a crawl needs a seed URL that was not supplied, identify that missing input. Do not invent a site or silently reuse an unrelated earlier topic. " +
            "Include observed errors, their scope, and concrete recovery steps. Distinguish pending discovery from disabled permissions."
    }

    companion object {
        private val capability = Regex("(?iu)(?<![\\p{L}\\p{N}_])(?:web[ _-]?search|web_search|search(?:ing)?|crawl(?:er|ing)?|read_url)(?![\\p{L}\\p{N}_])")
        private val diagnostic = Regex("(?iu)\\b(?:test|tests|testing|diagnos(?:e|tic|tics)|troubleshoot|audit|examine|check|verify)\\b")
        private val conceptual = Regex("(?iu)^\\s*(?:please\\s+)?(?:explain|describe|what\\s+(?:is|are)|how\\s+(?:does|do|to)|write\\s+(?:a|the|some)\\s+(?:crawler|search|test|code)|implement|build|design)\\b")
        private val offline = Regex("(?iu)\\b(?:do not|don't|never|without|avoid)\\s+(?:using\\s+)?(?:the\\s+)?(?:web|internet|online|live|external)(?:\\s+(?:search|tools?|access|browsing))?\\b|\\b(?:offline only|supplied (?:evidence|sources) only)\\b")

        fun from(task: String): SourceAcquisitionIntent {
            if (offline.containsMatchIn(task) || conceptual.containsMatchIn(task)) return SourceAcquisitionIntent(false, false, false)
            val matches = capability.findAll(task).filterNot { match ->
                val prefix = task.substring(maxOf(0, match.range.first - 48), match.range.first)
                Regex("(?iu)(?:do not|don't|never|avoid|without)(?:\\s+(?:run|use|test|testing|using|the|any|a))*\\s+$").containsMatchIn(prefix)
            }.toList()
            val search = matches.any { it.value.contains("search", ignoreCase = true) }
            val crawl = matches.any { it.value.startsWith("crawl", ignoreCase = true) || it.value.equals("read_url", ignoreCase = true) }
            return SourceAcquisitionIntent(search, crawl, (search || crawl) && diagnostic.containsMatchIn(task), matches.any { it.value.startsWith("crawl", ignoreCase = true) })
        }
    }
}
