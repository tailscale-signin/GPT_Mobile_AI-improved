package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.BuildConfig
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * What limited a tool test and only the owner of the account can change.
 *
 * Each step needs proof from the run itself: the access that GitHub reported, a check that was left out,
 * the branch that was read, or a failed check without a log. Without that proof the step is absent. A step
 * never changes the result of the test, and the app never carries it out.
 */
internal object GitHubOwnerSteps {
    data class Step(val code: String, val title: String, val detail: String)

    /** The build that runs the test. A blank branch means that the build did not record one. */
    data class Build(val repository: String, val branch: String, val commit: String)

    const val BROAD_ACCESS = "BROAD_GITHUB_ACCESS"
    const val OTHER_BRANCH = "APP_BUILT_FROM_OTHER_BRANCH"
    const val GATEWAY = "GATEWAY_NOT_ASSIGNED"
    const val LOGS_OFF = "APP_LOGS_OFF"

    /** Rights that reach beyond the work in one repository, the most harmful first. */
    private val broadScopes = linkedMapOf(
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
    private const val NAMED_RIGHTS = 3

    fun runningBuild() = Build(BuildConfig.APP_SOURCE_REPOSITORY, BuildConfig.APP_SOURCE_BRANCH, BuildConfig.APP_COMMIT)

    /** A private conversation is never logged, so the switch does not limit it. */
    fun logsOff(): Boolean = !AppLogRecorder.enabled.value && !AppLogRecorder.privateSessionActive

    fun from(
        checkpoint: JsonObject,
        receipts: Collection<JsonObject>,
        failed: Boolean,
        build: Build = runningBuild(),
        logsOff: Boolean = logsOff()
    ): List<Step> {
        val context = ((checkpoint["conformance_report"] as? JsonObject)?.get("revision_state") as? JsonObject)?.get("context") as? JsonObject
        return listOfNotNull(
            broadAccess(receipts, context?.text("repository").orEmpty()),
            otherBranch(context, build),
            missingGateway(checkpoint),
            Step(
                LOGS_OFF,
                "Turn on app logs",
                "App logging is off, so an export of this run holds no app log for the failed checks. On the issue report screen, turn on \"Capture application logs for future troubleshooting\". Then run the test again."
            ).takeIf { failed && logsOff }
        )
    }

    private fun broadAccess(receipts: Collection<JsonObject>, repository: String): Step? {
        val trusted = receipts.filter { it["trusted"] == JsonPrimitive(true) }
        // A replaced sign-in must not inherit the access of the one before it.
        val identity = trusted.lastOrNull { it.identity().isNotBlank() }?.identity()
        val scopes = trusted.filter { it.identity().isBlank() || it.identity() == identity }.asReversed().firstNotNullOfOrNull { receipt ->
            ((receipt["execution"] as? JsonObject)?.get("api_observations") as? JsonArray).orEmpty().asReversed().firstNotNullOfOrNull { row ->
                ((row as? JsonObject)?.get("permission_observation") as? JsonObject)?.text("oauth_scopes")?.takeIf(String::isNotBlank)
            }
        }?.split(',')?.map(String::trim)?.toSet() ?: return null
        val rights = broadScopes.filterKeys { it in scopes }.values.toList()
        if (rights.isEmpty()) return null
        val more = (rights.size - NAMED_RIGHTS).takeIf { it > 0 }?.let { " It has $it more ${if (it == 1) "right" else "rights"} of this kind." }.orEmpty()
        return Step(
            BROAD_ACCESS,
            "Limit the GitHub sign-in",
            "GitHub reports that this sign-in can also ${rights.take(NAMED_RIGHTS).joined()}.$more A chat about a repository does not need that. Create a fine-grained token for ${repository.ifBlank { "this repository" }} only, use it for the GitHub connection and revoke the old token."
        )
    }

    private fun otherBranch(context: JsonObject?, build: Build): Step? {
        val tested = context?.text("branch").orEmpty()
        if (tested.isBlank() || build.branch.isBlank() || tested == build.branch || !context?.text("repository").equals(build.repository, true)) return null
        return Step(
            OTHER_BRANCH,
            "Select the branch of this app",
            "The test read $tested. This app was built from ${build.branch}, so failing checks and source on $tested can differ from the app that you use. To test the code of this app, select ${build.branch} for this chat."
        )
    }

    private fun missingGateway(checkpoint: JsonObject): Step? {
        val count = (checkpoint["capabilities"] as? JsonArray).orEmpty().count {
            it is JsonObject && it["required"] == JsonPrimitive(false) && it.text("exclusion_reason") == GitHubInapplicableChecks.GATEWAY_NOT_CONNECTED
        }
        if (count == 0) return null
        return Step(
            GATEWAY,
            "Assign a Gateway",
            "${if (count == 1) "One check runs" else "$count checks run"} only on a Gateway, and this chat used the phone's own map. Assign a Gateway to the profile of this chat and test again to include ${if (count == 1) "it" else "them"}."
        )
    }

    private fun List<String>.joined(): String = if (size < 2) joinToString() else dropLast(1).joinToString() + " and " + last()
    private fun JsonObject.identity(): String = text(GitHubIntegrationRunContext.AUTHORIZATION_IDENTITY)
    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
