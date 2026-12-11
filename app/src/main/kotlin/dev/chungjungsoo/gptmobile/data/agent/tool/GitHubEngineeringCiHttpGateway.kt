package dev.chungjungsoo.gptmobile.data.agent.tool

import org.json.JSONArray
import org.json.JSONObject

/** Complete bounded pagination; an incomplete collection can never establish a pass. */
internal class GitHubEngineeringCiHttpGateway(tokenProvider: suspend () -> String?, private val api: GitHubEngineeringApi = GitHubEngineeringApi(tokenProvider)) : GitHubEngineeringCiReceiptGateway {

    override suspend fun fetch(repositoryOwner: String, repositoryName: String, commitSha: String): List<EngineeringCheckReceipt> {
        require(commitSha.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")))
        val root = GitHubEngineeringApi.root(repositoryOwner, repositoryName)
        val checks = mutableListOf<EngineeringCheckReceipt>()
        var completed = false
        var expectedCount: Int? = null
        val runIds = mutableSetOf<Long>()
        for (page in 1..50) {
            val json = api.request("$root/commits/$commitSha/check-runs?filter=latest&per_page=100&page=$page")
            val envelope = JSONObject(json)
            val count = envelope.getInt("total_count")
            require(count in 0..5000)
            check(expectedCount == null || expectedCount == count) { "Check collection changed during pagination; retry inspection" }
            expectedCount = count
            val rows = envelope.getJSONArray("check_runs")
            for (i in 0 until rows.length()) check(runIds.add(rows.getJSONObject(i).getLong("id"))) { "Duplicate check-run page" }
            checks += GitHubEngineeringCiCheckParser.parse(json, commitSha)
            if (runIds.size == count) {
                completed = true
                break
            }
            check(rows.length() == 100 && runIds.size < count) { "Incomplete check-run collection" }
        }
        check(completed) { "Check-run pagination limit exceeded" }
        completed = false
        val statusIds = mutableSetOf<Long>()
        for (page in 1..50) {
            val rows = JSONArray(api.request("$root/commits/$commitSha/statuses?per_page=100&page=$page"))
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                check(statusIds.add(row.getLong("id"))) { "Duplicate commit-status page" }
                val state = row.getString("state")
                checks += EngineeringCheckReceipt(
                    row.getString("context"),
                    if (state == "pending") EngineeringCheckStatus.IN_PROGRESS else EngineeringCheckStatus.COMPLETED,
                    when (state) {
                        "success" -> EngineeringCheckConclusion.SUCCESS
                        "failure", "error" -> EngineeringCheckConclusion.FAILURE
                        else -> EngineeringCheckConclusion.UNKNOWN
                    },
                    commitSha,
                    row.getLong("id"),
                    source = "status",
                    startedAt = row.optString("created_at")
                )
            }
            if (rows.length() < 100) {
                completed = true
                break
            }
        }
        check(completed) { "Commit-status pagination limit exceeded" }
        return checks
    }

    /** GitHub branch protection plus active rulesets. Permission failures stay unavailable. */
    suspend fun requiredChecks(owner: String, repository: String, branch: String): Set<EngineeringRequiredCheck> {
        val root = GitHubEngineeringApi.root(owner, repository)
        val encoded = GitHubEngineeringApi.segment(branch)
        val required = mutableSetOf<EngineeringRequiredCheck>()
        try {
            val protection = JSONObject(api.request("$root/branches/$encoded/protection"))
            if (!protection.isNull("required_status_checks")) {
                val policy = protection.getJSONObject("required_status_checks")
                check(policy.has("checks") || policy.has("contexts")) { "Required checks are unavailable" }
                val checks = if (policy.has("checks")) policy.getJSONArray("checks") else JSONArray()
                for (i in 0 until checks.length()) required += requiredCheck(checks.getJSONObject(i), "app_id")
                val contexts = if (policy.has("contexts")) policy.getJSONArray("contexts") else JSONArray()
                for (i in 0 until contexts.length()) {
                    val name = contexts.getString(i)
                    require(name.isNotBlank())
                    if (required.none { it.name == name }) required += EngineeringRequiredCheck(name)
                }
            }
        } catch (error: EngineeringApiException) {
            if (error.category != "EXPLICIT_BRANCH_NOT_PROTECTED") throw error
        }
        for (page in 1..50) {
            val rules = JSONArray(api.request("$root/rules/branches/$encoded?per_page=100&page=$page"))
            check(rules.length() <= 100) { "Invalid branch rule page" }
            for (i in 0 until rules.length()) {
                val rule = rules.getJSONObject(i)
                if (rule.getString("type") != "required_status_checks") continue
                val checks = rule.getJSONObject("parameters").getJSONArray("required_status_checks")
                for (j in 0 until checks.length()) required += requiredCheck(checks.getJSONObject(j), "integration_id")
            }
            if (rules.length() < 100) return required
        }
        error("Branch rule pagination limit exceeded")
    }

    private fun requiredCheck(row: JSONObject, producer: String): EngineeringRequiredCheck {
        val name = row.getString("context")
        require(name.isNotBlank())
        val app = when (val value = row.opt(producer)) {
            null, JSONObject.NULL -> null
            is Int, is Long -> (value as Number).toLong().let {
                require(it > 0 || it == -1L && producer == "app_id")
                it.takeIf { id -> id > 0 }
            }
            else -> error("Invalid required check producer")
        }
        return EngineeringRequiredCheck(name, app)
    }
}
