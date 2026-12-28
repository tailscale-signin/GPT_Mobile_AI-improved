package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Denials only. Neither a missing scope header nor a token prefix establishes a grant. */
internal object GitHubCredentialScope {
    const val WARNING = "GitHub reported administrative or deletion permissions. Writes are paused. Replace this sign-in in Manage connections with a fine-grained token limited to this repository and revoke the old token."
    const val CLASSIC_WARNING = "This classic token can cover multiple repositories. For automatic writes, use a fine-grained token limited to this repository."

    /** Rights that reach beyond the work in one repository, the most harmful first. */
    val broadScopes: Map<String, String> = linkedMapOf(
        "delete_repo" to "delete repositories",
        "admin:enterprise" to "manage enterprises",
        "admin:org" to "manage organizations and their members",
        "admin:org_hook" to "manage organization webhooks",
        "site_admin" to "administer the GitHub server",
        "delete:packages" to "delete packages",
        "admin:public_key" to "manage your SSH keys",
        "admin:ssh_signing_key" to "manage your SSH signing keys",
        "admin:gpg_key" to "manage your GPG keys"
    )

    enum class Risk { UNCONFIRMED, CLASSIC, EXCESSIVE }

    // UI observers must recheck only their own connection. No credential or digest is published.
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    @Synchronized
    fun connectionChanged() {
        revision.value++
    }

    private val blocked = mutableSetOf<String>()
    private const val MAX_DENIALS = 256
    private val classicPrefix = "ghp_".toByteArray()

    fun excessive(reported: String?): Boolean = reported?.splitToSequence(',')?.any { it.trim().lowercase() in broadScopes } == true

    private fun digest(host: String, token: ByteArray): String =
        MessageDigest.getInstance("SHA-256").apply { update((host.lowercase() + "\u0000").toByteArray()) }.digest(token).toHexString()

    @Synchronized
    fun observe(host: String, token: String, reported: String?) {
        if (token.isBlank() || !excessive(reported) || blocked.size >= MAX_DENIALS) return
        val bytes = token.toByteArray()
        try {
            if (blocked.add(digest(host, bytes))) connectionChanged()
        } finally {
            bytes.fill(0)
        }
    }

    @Synchronized
    fun risk(host: String, token: ByteArray): Risk = when {
        blocked.size >= MAX_DENIALS || digest(host, token) in blocked -> Risk.EXCESSIVE
        classicPrefix.indices.all { token.getOrNull(it) == classicPrefix[it] } -> Risk.CLASSIC
        else -> Risk.UNCONFIRMED
    }

    @Synchronized
    fun requireWritable(host: String, token: String) {
        if (blocked.isEmpty()) return
        val bytes = token.toByteArray()
        try {
            check(risk(host, bytes) != Risk.EXCESSIVE) { WARNING }
        } finally {
            bytes.fill(0)
        }
    }
}
