package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ToolSchemaProjectionCacheTest {
    @Test fun unchangedExactDefinitionsReuseTheSameImmutableProjection() {
        val cache = ToolSchemaProjectionCache()
        val tool = tool()
        val first = requireNotNull(cache.project(tool, "logs"))
        assertSame(first, cache.project(tool.copy(), "logs"))
        assertEquals(GitHubActionSchema.project(tool, "logs"), first)
        assertNull(cache.project(tool, "cancel"))
        assertNull(cache.project(tool, "cancel"))
    }

    @Test fun annotationsCapabilitiesDependenciesAndAliasChangesInvalidateReuse() {
        val cache = ToolSchemaProjectionCache()
        val tool = tool()
        val first = requireNotNull(cache.project(tool, "logs"))
        for (changed in listOf(
            tool.copy(description = "Changed help"),
            tool.copy(capabilities = setOf(AgentToolCapability.GITHUB)),
            tool.copy(dependsOn = setOf("authorized_guard")),
            tool.copy(contractVersion = AgentContractVersion(1, 1)),
            tool.copy(githubSelectedRepository = "owner/other"),
            tool.copy(githubSelectedRef = "refs/heads/other"),
            tool.copy(normalizeMcpScalars = true),
            tool.copy(schemaProjection = AgentToolSchemaProjection(tool.inputSchema, tool.inputSchema)),
            tool.copy(name = "github_ci__other")
        )) {
            assertNotSame(first, cache.project(changed, "logs"))
            assertEquals(GitHubActionSchema.project(changed, "logs"), cache.project(changed, "logs"))
        }
    }

    @Test fun revokedOrChangedAuthorizedDefinitionsRetireTheirCachedOffers() {
        val cache = ToolSchemaProjectionCache()
        val tool = tool()
        val first = cache.project(tool, "logs")
        cache.retainAuthorized(listOf(tool.copy()))
        assertSame(first, cache.project(tool, "logs"))
        cache.retainAuthorized(emptyList())
        val reauthorized = cache.project(tool, "logs")
        assertNotSame(first, reauthorized)
        assertEquals(first, reauthorized)
        cache.retainAuthorized(listOf(tool.copy(githubSelectedRepository = "owner/other")))
        assertNotSame(reauthorized, cache.project(tool, "logs"))
        val retained = cache.project(tool, "logs")
        cache.retainAuthorized(listOf(tool.copy(modelVisible = false)))
        assertNotSame(retained, cache.project(tool, "logs"))
    }

    @Test fun callerMutationCannotPoisonACachedProjectionOrGrantARemovedAction() {
        val actions = mutableListOf(JsonPrimitive("logs"), JsonPrimitive("runs"))
        val original = tool(actions = JsonArray(actions))
        val cache = ToolSchemaProjectionCache()
        val first = requireNotNull(cache.project(original, "logs"))
        actions.clear()
        actions += JsonPrimitive("runs")
        assertNull(cache.project(original, "logs"))
        assertEquals(JsonArray(listOf(JsonPrimitive("logs"))), ((first.inputSchema["properties"] as JsonObject)["action"] as JsonObject)["enum"])
        assertNotSame(first, cache.project(original, "runs"))
    }

    @Test fun boundedCacheEvictsOlderSchemasWithoutChangingSelection() {
        val cache = ToolSchemaProjectionCache(capacity = 1)
        val tool = tool()
        val first = cache.project(tool, "logs")
        cache.project(tool, "runs")
        val restored = cache.project(tool, "logs")
        assertNotSame(first, restored)
        assertEquals(first, restored)
    }

    private fun tool(actions: JsonArray = JsonArray(listOf(JsonPrimitive("logs"), JsonPrimitive("runs")))) = AgentToolDefinition(
        "github_ci__native",
        "Inspect current CI",
        buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "action",
                        buildJsonObject {
                            put("type", "string")
                            put("enum", actions)
                        }
                    )
                    put(
                        "job_id",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                        }
                    )
                    put("head_sha", buildJsonObject { put("type", "string") })
                }
            )
        }
    )
}
