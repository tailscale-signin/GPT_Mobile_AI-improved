package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubOwnerStepsTest {
    private val build = GitHubOwnerSteps.Build("owner/repo", "feature/kit", "c".repeat(40))

    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    private fun checkpoint(branch: String? = "feature/kit", repository: String = "owner/repo", vararg excluded: String) = buildJsonObject {
        put(
            "conformance_report",
            buildJsonObject {
                put(
                    "revision_state",
                    buildJsonObject {
                        put("context", branch?.let { json("""{"repository":"$repository","branch":"$it","commit_sha":"${"a".repeat(40)}"}""") } ?: JsonNull)
                    }
                )
            }
        )
        put(
            "capabilities",
            JsonArray(excluded.mapIndexed { index, code -> json("""{"id":"repository_graph:$index","required":false,"exclusion_reason":"$code"}""") } + json("""{"id":"github_context:status","required":true,"status":"PASSED"}"""))
        )
    }

    private fun receipt(scopes: String?, identity: String = "one", trusted: Boolean = true) = json(
        """{"trusted":$trusted,"github_authorization_identity_sha256":"$identity","execution":{"api_observations":[
            {"permission_observation":{"token_scopes_state":"${if (scopes == null) "NOT_REPORTED" else "REPORTED"}"${scopes?.let { ",\"oauth_scopes\":\"$it\"" }.orEmpty()}}}]}}"""
    ).let { JsonObject(it - "github_authorization_identity_sha256" + (GitHubIntegrationRunContext.AUTHORIZATION_IDENTITY to JsonPrimitive(identity))) }

    private fun steps(
        checkpoint: JsonObject = checkpoint(),
        receipts: List<JsonObject> = emptyList(),
        failed: Boolean = false,
        build: GitHubOwnerSteps.Build = this.build,
        logsOff: Boolean = false
    ) = GitHubOwnerSteps.from(checkpoint, receipts, failed, build, logsOff)

    @Test fun aRunWithoutALimitNeedsNoStep() {
        assertEquals(emptyList<Any>(), steps(receipts = listOf(receipt("repo, workflow, read:org"), receipt(null))))
        assertEquals(emptyList<Any>(), steps(checkpoint(branch = null)))
        assertEquals(emptyList<Any>(), steps(JsonObject(emptyMap())))
    }

    /** The recorded phone run used a sign-in that could delete repositories and manage an enterprise. */
    @Test fun aSignInThatReachesBeyondTheRepositoryIsNamed() {
        val recorded = "admin:enterprise, admin:gpg_key, admin:org, admin:org_hook, admin:public_key, admin:repo_hook, admin:ssh_signing_key, delete:packages, delete_repo, gist, repo, workflow"
        val step = steps(receipts = listOf(receipt(recorded), receipt(null))).single()
        assertEquals(GitHubOwnerSteps.BROAD_ACCESS, step.code)
        assertTrue(step.detail, "can also delete repositories, manage enterprises and manage organizations and their members. It has 5 more rights of this kind." in step.detail)
        assertTrue(step.detail, "fine-grained token for owner/repo only" in step.detail)
        val single = steps(receipts = listOf(receipt("repo, delete_repo"))).single().detail
        assertTrue(single, "can also delete repositories. A chat" in single)
        // An untrusted reply proves nothing, and a new sign-in does not inherit the old access.
        assertEquals(emptyList<Any>(), steps(receipts = listOf(receipt(recorded, trusted = false))))
        assertEquals(emptyList<Any>(), steps(receipts = listOf(receipt(recorded), receipt(null, identity = "two"))))
        assertEquals(emptyList<Any>(), steps(receipts = listOf(receipt(recorded), receipt("repo", identity = "one"))))
    }

    @Test fun onlyAKnownDifferenceBetweenAppAndTestIsNamed() {
        val step = steps(checkpoint("main")).single()
        assertEquals(GitHubOwnerSteps.OTHER_BRANCH, step.code)
        assertTrue(step.detail, "The test read main. This app was built from feature/kit" in step.detail)
        assertEquals(emptyList<Any>(), steps(checkpoint("feature/kit")))
        assertEquals(emptyList<Any>(), steps(checkpoint("main", "other/repo")))
        assertEquals(emptyList<Any>(), steps(checkpoint("main"), build = build.copy(branch = "")))
        assertEquals(emptyList<Any>(), steps(checkpoint("main"), build = build.copy(repository = "")))
    }

    @Test fun checksThatNeedAGatewayAreCounted() {
        val gateway = GitHubInapplicableChecks.GATEWAY_NOT_CONNECTED
        val several = steps(checkpoint(excluded = arrayOf(gateway, "EXCLUDED_REPOSITORY_HAS_NO_ISSUES", gateway))).single()
        assertEquals(GitHubOwnerSteps.GATEWAY, several.code)
        assertTrue(several.detail, several.detail.startsWith("2 checks run only on a Gateway") && several.detail.endsWith("include them."))
        val one = steps(checkpoint(excluded = arrayOf(gateway))).single().detail
        assertTrue(one, one.startsWith("One check runs only on a Gateway") && one.endsWith("include it."))
        assertEquals(emptyList<Any>(), steps(checkpoint(excluded = arrayOf("EXCLUDED_REPOSITORY_HAS_NO_ISSUES"))))
    }

    @Test fun logsAreAskedForOnlyWhenAFailureNeedsThem() {
        assertEquals(listOf(GitHubOwnerSteps.LOGS_OFF), steps(failed = true, logsOff = true).map { it.code })
        assertEquals(emptyList<Any>(), steps(failed = true, logsOff = false))
        assertEquals(emptyList<Any>(), steps(failed = false, logsOff = true))
    }

    /** Local builds have no branch from CI, so they never claim a difference. */
    @Test fun theRunningBuildNamesItsSource() {
        val running = GitHubOwnerSteps.runningBuild()
        assertTrue(running.commit.isNotBlank())
        assertFalse(running.branch.contains('"') || running.branch.contains(' '))
    }
}
