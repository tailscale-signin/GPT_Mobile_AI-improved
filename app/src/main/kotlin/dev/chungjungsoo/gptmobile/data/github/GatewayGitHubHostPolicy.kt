package dev.chungjungsoo.gptmobile.data.github

/** A configured GitHub destination must match before any Gateway task or map request. */
internal object GatewayGitHubHostPolicy {
    fun identity(value: String?): String = GitHubApiOrigins.fromEndpoint(value?.let { if ("://" in it) it else "https://$it" }).hostIdentity

    fun requireMatch(selected: String?, advertised: String?, protocol: Int): String? {
        val expected = identity(selected)
        check(protocol == 1 || expected == "github.com") {
            "Update the selected Gateway to verify this GitHub Enterprise host before submitting work."
        }
        check(identity(advertised) == expected && (protocol != 1 || advertised != null)) {
            "The selected Gateway uses a different GitHub host. Restore the original connection before continuing."
        }
        return expected.takeUnless { it == "github.com" }
    }
}
