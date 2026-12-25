package dev.chungjungsoo.gptmobile.data.network.gateway

import java.net.URI
import kotlinx.serialization.Serializable

/** Public metadata only. The paired credential remains in its existing private owner. */
@Serializable
data class GatewayQualifiedReadRoute(
    val id: String,
    val qualificationId: String,
    val endpoint: String,
    val authoritySha256: String,
    val installationId: String,
    val principalId: String,
    val role: String,
    val qualifiedAtMillis: Long,
    val expiresAtMillis: Long,
    val originalRoute: Boolean = false
)

/** The immutable accepted task; a route selection grants no execution or mutation ownership. */
@Serializable
data class GatewayReadRouteScope(
    val profileUid: String,
    val originalEndpoint: String,
    val installationId: String,
    val principalId: String,
    val requestId: String,
    val jobId: String,
    val executionBindingId: String,
    val executionBindingSha256: String,
    val requestSha256: String,
    val repository: String,
    val branch: String,
    val taskScope: String,
    val sourceBranch: String? = null,
    val sourceSha: String? = null,
    val conversationId: String? = null
) {
    fun validate() {
        require(profileUid.isNotBlank() && profileUid.length <= 256 && originalEndpoint.length in 1..2048)
        require(installationId.matches(Regex("[A-Za-z0-9_.:-]{1,160}")) && principalId.length in 1..256)
        require(requestId.matches(Regex("[A-Za-z0-9_.:-]{1,160}")) && jobId.matches(Regex("eng_[a-f0-9]{32}")))
        require(executionBindingId.matches(Regex("bind_[a-f0-9]{32}")))
        require(executionBindingSha256.matches(HASH) && requestSha256.matches(HASH))
        require(repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) && branch.length in 1..256)
        require(taskScope.matches(Regex("[a-z_]{1,64}")) && (sourceSha == null || sourceSha.matches(Regex("[a-f0-9]{40}"))))
        require(sourceBranch == null || sourceBranch.length in 1..256)
        require(conversationId == null || conversationId.matches(Regex("[A-Za-z0-9_.:-]{1,160}")))
        require(listOf(profileUid, originalEndpoint, principalId, branch, sourceBranch.orEmpty()).none { value -> value.any(Char::isISOControl) })
    }
}

@Serializable
data class GatewayReadRouteSelection(
    val handoffId: String,
    val routeId: String,
    val qualificationId: String,
    val endpoint: String,
    val fromEndpoint: String,
    val authoritySha256: String,
    val scope: GatewayReadRouteScope,
    val preparedAtMillis: Long,
    val startingRevision: Int,
    val startingCursor: Int,
    val originalRoute: Boolean = false
) {
    fun validate() {
        scope.validate()
        require(handoffId.matches(HEX_ID) && routeId.matches(HEX_ID) && qualificationId.matches(HEX_ID))
        require(authoritySha256.matches(HASH) && preparedAtMillis > 0)
        require(startingRevision >= 0 && startingCursor in -1..startingRevision)
        for (address in listOf(endpoint, fromEndpoint)) {
            val uri = URI(address)
            require(address.length <= 2048 && uri.scheme == "https" && !uri.host.isNullOrBlank())
            require(uri.userInfo == null && uri.query == null && uri.fragment == null && uri.rawPath.orEmpty() in setOf("", "/"))
            require(uri.port == -1 || uri.port in 1..65535)
        }
    }

    /** A saved route may read its exact task and the metadata required to authenticate it. */
    fun permits(path: String): Boolean {
        val uri = runCatching { URI(path) }.getOrNull() ?: return false
        if (uri.isAbsolute || uri.rawAuthority != null || uri.fragment != null || uri.rawPath != uri.path || uri.normalize().path != uri.path) return false
        val route = uri.path ?: return false
        if (route.contains("//") || route.contains('\\') || route.any(Char::isISOControl)) return false
        val job = "/gateway/engineering/jobs/${scope.jobId}"
        if (route == job) {
            val query = uri.rawQuery.orEmpty().split('&')
            if (query.size != 1 || !query[0].startsWith("after_revision=")) return false
            val cursor = query[0].substringAfter('=').toIntOrNull() ?: return false
            return cursor >= startingCursor
        }
        if (route.startsWith("$job/")) return true
        if (route in setOf("/gateway/capabilities", "/gateway/engineering/capabilities", "/gateway/identity")) return uri.query == null
        if (route == "/gateway/engineering/bindings/${scope.executionBindingId}/capabilities") return uri.query == null
        val conversation = scope.conversationId ?: return false
        val owned = "/gateway/conversations/$conversation"
        return route == owned || route.startsWith("$owned/")
    }
}

/** Persist PREPARED before a GET; OBSERVED requires the original task's validated response. */
@Serializable
data class GatewayReadRouteHandoff(
    val selection: GatewayReadRouteSelection,
    val state: String = "PREPARED",
    val observedRevision: Int? = null,
    val observedCursor: Int? = null,
    val observedAtMillis: Long? = null
) {
    fun validate() {
        selection.validate()
        require(state in setOf("PREPARED", "OBSERVED"))
        if (state == "PREPARED") {
            require(observedRevision == null && observedCursor == null && observedAtMillis == null)
        } else {
            require(observedRevision != null && observedRevision >= selection.startingRevision)
            require(observedCursor != null && observedCursor in selection.startingCursor..observedRevision)
            require(observedAtMillis != null && observedAtMillis >= selection.preparedAtMillis)
        }
    }

    fun observed(revision: Int, cursor: Int, now: Long): GatewayReadRouteHandoff =
        if (state == "OBSERVED") this else copy(state = "OBSERVED", observedRevision = revision, observedCursor = cursor, observedAtMillis = now).also { it.validate() }

    companion object {
        const val MAX_RETAINED = 32

        fun requireHistory(previous: List<GatewayReadRouteHandoff>, next: List<GatewayReadRouteHandoff>) {
            require(next.size in previous.size..MAX_RETAINED && next.map { it.selection.handoffId }.distinct().size == next.size)
            next.forEach { it.validate() }
            next.zipWithNext().forEach { (before, after) ->
                require(after.selection.scope == before.selection.scope && after.selection.fromEndpoint == before.selection.endpoint)
                require(after.selection.startingRevision >= (before.observedRevision ?: before.selection.startingRevision))
                require(after.selection.startingCursor >= (before.observedCursor ?: before.selection.startingCursor))
            }
            previous.zip(next).forEach { (before, after) ->
                require(before == after || before.state == "PREPARED" && after.state == "OBSERVED" && before.selection == after.selection) {
                    "The original read-route handoff receipt changed."
                }
            }
        }
    }
}

private val HASH = Regex("[a-f0-9]{64}")
private val HEX_ID = Regex("[a-f0-9]{32}")
