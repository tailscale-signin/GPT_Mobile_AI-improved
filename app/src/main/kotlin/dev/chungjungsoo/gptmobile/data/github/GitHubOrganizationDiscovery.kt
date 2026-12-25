package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Account discovery is separate from the authority of a selected repository job. */
internal object GitHubOrganizationDiscovery {
    const val ACTION = "list_organization_repositories"
    const val SCHEMA = "github.organization-repositories.v1"

    suspend fun inspect(
        arguments: JsonObject,
        accountBinding: String,
        read: suspend (String) -> JsonElement,
        pagination: (JsonElement, Int, Int) -> JsonObject?,
        requireCurrent: suspend () -> Unit
    ): JsonObject {
        val organization = arguments.text("organization")
        require(organization.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?"))) { "Choose an exact organization login." }
        val page = arguments.number("page", 1, 1000)
        val size = arguments.number("per_page", 30, 100)
        val expectedAccount = arguments.identity("expected_account_id", page > 1)
        val expectedOrganization = arguments.identity("expected_organization_id", page > 1)
        require(accountBinding.matches(Regex("[a-f0-9]{64}"))) { "Account discovery binding is unavailable." }
        val expectedBinding = arguments.text("expected_account_binding")
        require((page == 1 && "expected_account_binding" !in arguments) || expectedBinding == accountBinding) { "The selected GitHub connection or credential changed. Restart organization discovery." }
        requireCurrent()
        val account = read("/user") as? JsonObject ?: error("GitHub account identity is unavailable.")
        requireCurrent()
        val accountId = account.identity("id", true)!!
        require(expectedAccount == null || expectedAccount == accountId) { "The selected GitHub account changed. Restart organization discovery." }
        val metadata = read("/orgs/$organization") as? JsonObject ?: error("GitHub organization identity is unavailable.")
        requireCurrent()
        val organizationId = metadata.identity("id", true)!!
        require(metadata.text("login").equals(organization, true) && metadata.text("type") == "Organization") { "GitHub returned a different organization." }
        require(expectedOrganization == null || expectedOrganization == organizationId) { "The selected organization identity changed. Restart discovery." }
        val path = "/orgs/$organization/repos?type=all&sort=full_name&direction=asc&per_page=$size&page=$page"
        val body = read(path)
        requireCurrent()
        val records = body as? JsonArray ?: error("GitHub did not return an organization repository inventory.")
        require(records.size <= size) { "GitHub returned more repositories than the requested page." }
        val seen = mutableSetOf<Long>()
        val names = mutableSetOf<String>()
        val items = records.map { value ->
            val row = value as? JsonObject ?: error("Invalid organization repository record.")
            val id = row.identity("id", true)!!
            val owner = row["owner"] as? JsonObject ?: error("Repository owner identity is unavailable.")
            val name = row.text("name")
            val fullName = row.text("full_name")
            require(name.matches(Regex("[A-Za-z0-9_.-]{1,100}")) && fullName.equals("$organization/$name", true)) { "Repository belongs to a different organization." }
            require(owner.identity("id", true) == organizationId && owner.text("login").equals(organization, true)) { "Repository owner identity changed." }
            require(seen.add(id) && names.add(fullName.lowercase(java.util.Locale.ROOT))) { "Duplicate organization repository record." }
            val private = (row["private"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            require(private != null) { "Repository visibility is unavailable." }
            buildJsonObject {
                put("id", id)
                put("name", name)
                put("full_name", fullName)
                put("private", private)
                put(
                    "owner",
                    buildJsonObject {
                        put("id", organizationId)
                        put("login", organization)
                    }
                )
                row["default_branch"]?.let { branch ->
                    require(branch is JsonPrimitive && branch.isString && branch.content.length <= 1024 && branch.content.none(Char::isISOControl)) { "Invalid repository default branch." }
                    put("default_branch", branch)
                }
                require("permissions" !in row || row["permissions"] is JsonObject) { "Invalid observed repository permissions." }
                val observed = row["permissions"] as? JsonObject
                if (observed != null) {
                    put(
                        "permissions",
                        buildJsonObject {
                            for (permission in listOf("pull", "triage", "push", "maintain", "admin")) {
                                observed[permission]?.let { grant ->
                                    require(grant is JsonPrimitive && !grant.isString && grant.booleanOrNull != null) { "Invalid observed repository permission." }
                                    put(permission, grant)
                                }
                            }
                        }
                    )
                }
                put("permission_observation", if (observed == null) "NOT_REPORTED" else "REPORTED_BY_GITHUB")
            }
        }
        val links = pagination(body, page, size)
        require(links?.get("pagination_inconsistent") != JsonPrimitive(true)) { "GitHub repository continuation changed its origin, organization or query." }
        val more = (links?.get("has_more") as? JsonPrimitive)?.booleanOrNull ?: (records.size == size)
        require(!more || records.isNotEmpty()) { "An empty repository page cannot continue." }
        require(!more || page < 1000) { "Organization repository inventory remains incomplete at its page limit." }
        val next = if (more && page < 1000) page + 1 else null
        val result = buildJsonObject {
            put("schema", SCHEMA)
            put("account_id", accountId)
            put("account_binding", accountBinding)
            put("organization", organization)
            put("organization_id", organizationId)
            put("items", JsonArray(items))
            put("page", page)
            put("per_page", size)
            put("returned", items.size)
            put("has_more", more)
            put("page_complete", true)
            put("terminal_page_observed", !more)
            put("inventory_complete", page == 1 && !more)
            put("coverage", "ONE_PAGE_OF_CURRENT_ACCOUNT_VISIBLE_REPOSITORIES")
            put("atomic_snapshot", false)
            put("grants_write_authority", false)
            put("pagination_source", links?.get("pagination_source") ?: JsonPrimitive("CONSERVATIVE_PAGE_LENGTH"))
            put("pagination_limit_reached", more && next == null)
            if (next != null) {
                put("next_page", next)
                put(
                    "continuation",
                    buildJsonObject {
                        put("action", ACTION)
                        put("organization", organization)
                        put("page", next)
                        put("per_page", size)
                        put("expected_account_id", accountId)
                        put("expected_account_binding", accountBinding)
                        put("expected_organization_id", organizationId)
                    }
                )
            }
        }
        require(result.toString().encodeToByteArray().size <= 256 * 1024) { "Organization repository page exceeds the bounded result allowance." }
        requireCurrent()
        return result
    }

    fun queryIdentity(arguments: JsonObject, result: JsonObject? = null): JsonObject = buildJsonObject {
        put("action", ACTION)
        put("organization", arguments.text("organization").lowercase(java.util.Locale.ROOT))
        put("per_page", arguments["per_page"] ?: JsonPrimitive(30))
        (result?.get("account_id") ?: arguments["expected_account_id"])?.let { put("expected_account_id", it) }
        (result?.get("account_binding") ?: arguments["expected_account_binding"])?.let { put("expected_account_binding", it) }
        (result?.get("organization_id") ?: arguments["expected_organization_id"])?.let { put("expected_organization_id", it) }
    }

    fun isSavedSource(sourceIdentity: JsonObject): Boolean = sourceIdentity["saved_view_source_action"] == JsonPrimitive(ACTION)

    fun requireSavedBinding(sourceIdentity: JsonObject, currentBinding: String) {
        if (!isSavedSource(sourceIdentity)) return
        val observed = sourceIdentity.text("saved_view_account_binding")
        require(observed.matches(Regex("[a-f0-9]{64}")) && observed == currentBinding) {
            "The selected GitHub connection or credential no longer matches this saved organization inventory. Restart discovery."
        }
    }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    private fun JsonObject.number(key: String, default: Int, maximum: Int): Int = if (key !in this) {
        default
    } else {
        requireNotNull((get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..maximum }) { "Invalid $key." }
    }

    private fun JsonObject.identity(key: String, required: Boolean): Long? {
        if (key !in this && !required) return null
        return requireNotNull((get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 }) { "Missing or invalid $key." }
    }
}
