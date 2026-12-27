package dev.chungjungsoo.gptmobile.data.agent

/** Scope is a restriction on otherwise authorized tools. It never enables a plugin.
 * A mixed local/web request must not be sent verbatim as an automatic search query. */
internal data class WebAcquisitionScope(
    val searchAllowed: Boolean,
    val pagesAllowed: Boolean,
    val localLookup: Boolean
) {
    val automatic: Boolean get() = searchAllowed && pagesAllowed && !localLookup

    companion object {
        private const val NEGATIVE = """\b(?:do\s+not|don['’]?t|never|without|avoid|no)\s+(?:(?:use|using|run|running|perform|performing|call|calling|access|accessing)\s+)?(?:(?:a|an|the|any)\s+)?"""
        private val offline = Regex(
            """(?iu)$NEGATIVE(?:(?:web|internet|online)(?![ _-]search)|(?:live|external|network)\s+(?:tools?|access|browsing)|tools?)\b""" +
                """|\b(?:stay offline|offline only|supplied (?:evidence|sources) only|(?:use only|only use) (?:the )?(?:supplied|provided|attached) (?:text|evidence|documents?|files?|sources?))\b""" +
                """|\b(?:do not|don['’]t|never) research (?:on|using) the (?:web|internet)\b"""
        )
        private const val SEARCH_ACTION = """(?:(?:web|internet|online|external|live)[ _-]?)?(?:search(?:ing|es)?|look(?:ing)? (?:it |this |that )?up)\b"""
        private const val PAGE_ACTION = """(?:brows(?:e|ing)|crawl(?:ing)?|(?:open|read|visit|fetch|follow)(?:ing)?\s+(?:(?:the|these|any|this|those|supplied|provided)\s+){0,3}(?:pages?|links?|urls?|https?://))\b"""

        // Carry a denial across "or" alternatives, never across a separate instruction.
        private const val ALTERNATIVE = """(?:\s+(?:the\s+)?(?:web|internet|online))?\s+(?:or|nor)\s+"""
        private val noSearch = Regex("""(?iu)$NEGATIVE(?:$PAGE_ACTION$ALTERNATIVE)?$SEARCH_ACTION""")
        private val noPages = Regex("""(?iu)$NEGATIVE(?:$SEARCH_ACTION$ALTERNATIVE)?$PAGE_ACTION""")
        private val wantsPage = Regex("""(?iu)\b(?:read_url|(?:read|open|fetch|crawl|visit)\s+(?:(?:\[([^\]\r\n]{0,512})\]\(|[<(\x60])?https?://|(?:(?:the|a|this|that|supplied|given|provided|linked)\s+){0,3}(?:pages?|links?|urls?)\b))""")
        private val wantsSearch = Regex("""(?iu)\b(?:web[ _-]?search|search\s+(?:for|online|the web|the internet))\b""")

        // A topic such as "search my notes for web search" is not a second instruction.
        private val explicitWeb = Regex(
            """(?iu)(?:^|[.;,!?]|\b(?:and|also|then))\s*(?:please\s+)?(?:use\s+)?""" +
                """(?:web[ _-]?search|(?:search|browse)\s+(?:(?:the|on the)\s+)?(?:web|internet|online)|look (?:it |this |that )?up online)\b"""
        )
        private const val COLLECTION = """(?:(?:my|our|this|these|your|the|saved|local|attached|provided|supplied|previous|recent|private|current)\s+){1,4}(?:github\s+)?(?:chat history|chats?|conversations?|messages?|emails?|inbox|notes?|files?|documents?|attachments?|folders?|repo(?:sitory)?|codebase|commits?|pull requests?|issues?|favourites?|favorites?|bookmarks?)\b"""
        private val localDocs = Regex("""(?iu)\b(?:my|our|local|attached|supplied|provided|saved|private)\s+(?:docs?|pdfs?|spreadsheets?)\b""")
        private val localSearch = Regex(
            """(?iu)\b(?:search(?:ing)?|look (?:it |this |that )?up)\s+(?:(?:only|in|through|across|within)\s+){0,2}(?:$COLLECTION|chat history\b|attachments?\b|favourites?\b|favorites?\b)""" +
                """|\b(?:in|within|across|from)\s+$COLLECTION"""
        )

        fun from(task: String): WebAcquisitionScope {
            val local = localSearch.containsMatchIn(task) || localDocs.containsMatchIn(task)
            if (offline.containsMatchIn(task) || local && !explicitWeb.containsMatchIn(task)) return WebAcquisitionScope(false, false, local)
            val denySearch = noSearch.containsMatchIn(task)
            val denyPages = noPages.containsMatchIn(task)
            // Preserve the separately requested operation, e.g. "Do not search. Read the supplied URL."
            return WebAcquisitionScope(
                !denySearch && (!denyPages || wantsSearch.containsMatchIn(task)),
                !denyPages && (!denySearch || wantsPage.containsMatchIn(task)),
                local
            )
        }
    }
}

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

        fun from(task: String, scope: WebAcquisitionScope = WebAcquisitionScope.from(task)): SourceAcquisitionIntent {
            if ((!scope.searchAllowed && !scope.pagesAllowed) || conceptual.containsMatchIn(task)) return SourceAcquisitionIntent(false, false, false)
            val matches = capability.findAll(task).filterNot { match ->
                val prefix = task.substring(maxOf(0, match.range.first - 48), match.range.first)
                Regex("(?iu)(?:do not|don't|never|avoid|without)(?:\\s+(?:run|use|test|testing|using|the|any|a))*\\s+$").containsMatchIn(prefix)
            }.toList()
            val search = scope.searchAllowed && matches.any { it.value.contains("search", ignoreCase = true) }
            val crawl = scope.pagesAllowed && matches.any { it.value.startsWith("crawl", ignoreCase = true) || it.value.equals("read_url", ignoreCase = true) }
            return SourceAcquisitionIntent(search, crawl, (search || crawl) && diagnostic.containsMatchIn(task), crawl && matches.any { it.value.startsWith("crawl", ignoreCase = true) })
        }
    }
}
