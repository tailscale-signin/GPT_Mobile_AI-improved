package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.HtmlArtifactIntent
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent

/**
 * A request for a picture of an interface, such as "design a menu like this card, use our repo".
 *
 * The repository can inspire a concept. A concept changes no file, so nothing can prove that it was
 * implemented, and asking for that proof withholds a finished design. Only a request that names the code,
 * a branch or a publication as its destination is engineering work.
 */
internal object GitHubDesignRequest {
    private const val DESTINATION = "(?:the |our |my |this |your )?(?:selected |current |existing )?(?:android |mobile )?(?:app(?:lication)?|repo(?:sitory)?|project|codebase|code|source)\\b"
    private val engineering = Regex(
        "(?i)\\b(?:implement(?:s|ed|ing|ation)?|commit(?:s|ted)?|push|merge|pull requests?|prs?|branch(?:es)?|patch(?:es)?|refactor|fix(?:es)?|bugs?|tests?|compile|deploy|release|publish|ci|diffs?)\\b" +
            "|\\b[\\w-]+\\.(?:kts?|java|xml|swift|tsx?|jsx?|py|gradle)\\b"
    )

    // "Add a menu to our app" changes the app. "Create a menu like the one in our app" only looks at it.
    private val destination = Regex(
        "(?i)\\b(?:add|put|integrate|wire|insert|place|ship|replace|change|update|edit|modify|extend|move|remove|rewrite|redesign|rebuild|create|build|make|generate)\\b" +
            "(?:(?!\\b(?:like|similar|inspired|based|from|using|use|match(?:es|ing)?|reference|referencing|resembl(?:es|ing)|modell?ed|look(?:s|ing)? at)\\b)[^.!?;\\n]){0,120}?" +
            "\\b(?:in|into|to|inside|within|across)\\s+$DESTINATION"
    )
    private val reference = Regex("(?i)\\b(?:repo(?:sitory)?|codebase|github|source code)\\b|\\b(?:our|my|this|the)\\s+(?:app(?:lication)?|project)\\b")

    private val pointing = Regex("(?i)\\b(?:like|as|similar to|inspired by|based on|match(?:es|ing)?|using|from|revise|redesign|change|improve) (?:this|that|these|the (?:one|card|design|style|image|picture) (?:above|below))\\b")
    private val fullName = Regex("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")

    fun matches(task: String): Boolean = matchesIntent(GitHubRequestMaterial.project(GitHubTaskContinuity.request(task)).intent)

    /** [request] is the person's own wording, without pasted source or reports. */
    fun matchesIntent(request: String): Boolean {
        val text = request.trim()
        if (text.isEmpty() || !UiDemoIntent.requested(text) && !HtmlArtifactIntent.requested(text)) return false
        return !engineering.containsMatchIn(text) && !destination.containsMatchIn(text)
    }

    /** The person points at their code as inspiration, so its read tools should be at hand. */
    fun readsRepository(task: String): Boolean = matches(task) && reference.containsMatchIn(GitHubTaskContinuity.request(task))

    /**
     * Reading a few relevant files is welcome. Exploring a whole repository costs time and adds unrelated features.
     * In a chat with several profiles, "this" is the design that the person sent, not one of the earlier replies.
     */
    fun guidance(task: String, repository: String? = null): String {
        if (!matches(task)) return ""
        return buildString {
            if (pointing.containsMatchIn(GitHubTaskContinuity.request(task))) {
                append("\n\"This\" means the design, code or image that the person supplied last. Take its colors, corners and spacing from there before you look at an earlier reply. Keep its text and behavior as supplied, and do not invent actions for it.\n")
            }
            if (readsRepository(task)) {
                val name = repository?.takeIf(fullName::matches)?.let { "$it is" } ?: "The repository is"
                append("\n$name a reference for this concept. If read tools are available, look at a few navigation, screen or theme files that name the real entries, then answer. ")
                append("Leave out features that you did not find there or that the person did not name. If nothing could be read, still deliver the design and say in one sentence that repository details are pending. ")
                append("A concept changes no file: do not report an implementation, a test or a commit.\n")
            }
        }
    }
}
