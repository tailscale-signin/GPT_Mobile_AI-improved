package dev.chungjungsoo.gptmobile.data.github

/** Selected-workspace reconstruction is outside these four exact whole-turn controls. */
class GitHubConversationContext private constructor() {
    val owner: String get() = error("Selected workspace is not executed")
    val repo: String get() = error("Selected workspace is not executed")
    val ref: String get() = error("Selected workspace is not executed")
    val mainProfileUid: String get() = error("Selected workspace is not executed")
    fun sameWorkspace(other: GitHubConversationContext): Boolean = error("Selected workspace is not executed")
}
