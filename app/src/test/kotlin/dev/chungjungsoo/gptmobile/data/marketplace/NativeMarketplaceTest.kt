package dev.chungjungsoo.gptmobile.data.marketplace

import android.app.Application
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.NativeMarketplaceTool
import dev.chungjungsoo.gptmobile.data.agent.tool.executionAdmission
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.catalog.MarketplaceRuntime
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.permissions.ToolApprovalDao
import dev.chungjungsoo.gptmobile.data.permissions.ToolApprovalManager
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NativeMarketplaceTest {

    @Test
    fun corruptRegistryRequiresExplicitDisabledRepair() = runBlocking {
        val file = files.newFile("damaged-registry.json").apply { writeText("{broken") }
        val registry = NativeMarketplaceRegistry(file, mockk(relaxed = true))
        var rejected = false
        try {
            registry.load()
        } catch (_: MarketplaceRegistryRepairRequired) {
            rejected = true
        }
        assertTrue(rejected)
        val id = GitHubMarketplaceCatalog.packages.first { NativeMarketplaceCatalog.supports(it) }.id
        registry.repairFromVerifiedPackages(setOf(id, "unknown-package"))
        assertEquals(setOf(id), registry.load().keys)
        assertFalse(registry.load().getValue(id).enabled)
        assertEquals(null, registry.load().getValue(id).credentialRef)
        assertTrue(files.root.listFiles().orEmpty().any { it.name.startsWith("damaged-registry.json.corrupt-") })
    }

    @Test fun everyDownloadableNativeAdapterHasExecutableDefinitionsAndARequestBuilder() {
        val entries = GitHubMarketplaceCatalog.packages.filter { it.runtime == MarketplaceRuntime.NATIVE }
        assertTrue(entries.isNotEmpty())
        entries.forEach { entry ->
            assertTrue(entry.id, NativeMarketplaceCatalog.supports(entry))
            val definitions = NativeMarketplaceCatalog.definitions(entry)
            assertTrue(entry.id, definitions.isNotEmpty())
            definitions.forEach definitionLoop@{ definition ->
                val operation = definition.name.substringAfterLast("__")
                val fields = NativeMarketplaceCatalog.operations.getValue(entry.provider).getValue(operation)
                val arguments = buildJsonObject {
                    fields.forEach { field ->
                        when {
                            field.endsWith("latitude") -> put(field, 43.0)
                            field.endsWith("longitude") -> put(field, -79.0)
                            field == "organization_id" -> put(field, "123")
                            field == "resource_id" -> put(field, "resource-id")
                            field == "place_id" -> put(field, "ChIJ_test-123")
                            else -> put(field, "Toronto")
                        }
                    }
                }
                NativeMarketplaceCatalog.validate(entry.provider, operation, arguments)
                val config = NativeProviderConfiguration(NativePluginInstallation(endpoint = "https://managed.example/api", endpoints = mapOf("geocode" to "https://managed.example/geocode", "restrooms" to "https://managed.example/overpass")), "test-key")
                if (entry.provider == "universal-marketplace") {
                    assertEquals(dev.chungjungsoo.gptmobile.data.universalmarketplace.MarketplaceContract.inputSchema, definition.inputSchema)
                    assertTrue(runCatching { NativeMarketplaceRequests.build(entry, operation, arguments, config) }.isFailure)
                    return@definitionLoop
                }
                val request = NativeMarketplaceRequests.build(entry, operation, arguments, config)
                assertEquals("https", request.url.scheme)
                assertTrue(request.url.host.isNotBlank())
                assertFalse(request.url.toString().contains("builtin://"))
            }
        }
    }

    @Test fun universalMarketplaceSettingsPersistWithoutKeysAndToolDispatchHonorsDisable() = runBlocking {
        val entry = entry("universal-marketplace")
        val registry = registry()
        registry.install(entry)
        registry.setEnabled(entry, true)
        val config = dev.chungjungsoo.gptmobile.data.universalmarketplace.UniversalMarketplaceSettings(city = "Toronto", maxResults = 100)
        registry.configureUniversal(config)
        assertEquals(config, registry().configuration(entry).installation.universalMarketplace)
        assertTrue(vault.records.isEmpty())
        val tool = dev.chungjungsoo.gptmobile.data.agent.tool.UniversalMarketplaceTool(
            { registry.configuration(entry).installation.universalMarketplace },
            { registry.load()[entry.id]?.enabled == true }
        )
        assertFalse(tool.execute("a", buildJsonObject { put("query", "graphics card") }).isError)
        assertEquals(0, registry.load().getValue(entry.id).usageCount)
        registry.setEnabled(entry, false)
        assertTrue(tool.execute("b", buildJsonObject { put("query", "graphics card") }).isError)
    }

    @Test fun googlePlacesNearbyAndDetailsUseCorrectHeadersCoordinatesAndSafeIds() = runBlocking {
        val entry = entry("google-places")
        val registry = registry()
        registry.install(entry)
        registry.configure(entry, "", "private-test-key", 3, 50)
        registry.setEnabled(entry, true)
        val config = registry.configuration(entry)
        val nearby = NativeMarketplaceRequests.build(
            entry,
            "nearby",
            buildJsonObject {
                put("latitude", 43.0)
                put("longitude", -79.0)
            },
            config
        )
        assertEquals("POST", nearby.method)
        assertEquals("/v1/places:searchNearby", nearby.url.encodedPath)
        assertEquals("private-test-key", nearby.header("X-Goog-Api-Key"))
        assertEquals(null, nearby.header("Authorization"))
        val buffer = okio.Buffer()
        nearby.body!!.writeTo(buffer)
        val body = kotlinx.serialization.json.Json.parseToJsonElement(buffer.readUtf8()).jsonObject
        assertEquals(JsonPrimitive(43.0), body.getValue("locationRestriction").jsonObject.getValue("circle").jsonObject.getValue("center").jsonObject["latitude"])
        val details = NativeMarketplaceRequests.build(entry, "details", buildJsonObject { put("place_id", "ChIJ_test-123") }, config)
        assertEquals("GET", details.method)
        assertEquals("/v1/places/ChIJ_test-123", details.url.encodedPath)
        assertTrue(details.header("X-Goog-FieldMask").orEmpty().contains("displayName"))
        assertTrue(runCatching { NativeMarketplaceRequests.build(entry, "details", buildJsonObject { put("place_id", "../../secrets") }, config) }.isFailure)
    }

    @get:Rule val files = TemporaryFolder()
    private val vault = MemoryVault()
    private fun entry(provider: String) = (GitHubMarketplaceCatalog.packages + GitHubMarketplaceCatalog.legacyPackages).single { it.provider == provider }
    private fun registry(file: File = File(files.root, "plugins.json")) = NativeMarketplaceRegistry(file, vault)

    @Test fun legacyOpenStreetMapInstallationsBecomeOneDurableServiceWithTheirChoicesPreserved() = runBlocking {
        val file = File(files.root, "plugins.json")
        file.writeText(
            kotlinx.serialization.json.Json.encodeToString(
                kotlinx.serialization.serializer<Map<String, NativePluginInstallation>>(),
                mapOf(
                    "optional-nominatim" to NativePluginInstallation(enabled = false, endpoint = "https://maps.example/search", maxResults = 5, dailyLimit = 25, usageDay = "2026-10-07", usageCount = 3),
                    "optional-overpass" to NativePluginInstallation(enabled = true, endpoint = "https://maps.example/interpreter", usageDay = "2026-10-07", usageCount = 4, nextRequestAt = 1234)
                )
            )
        )
        val record = registry(file).load().getValue("optional-openstreetmap")
        assertEquals(setOf("geocode", "restrooms"), record.endpoints.keys)
        assertEquals(setOf("geocode"), record.disabledOperations)
        assertTrue(record.enabled)
        assertEquals(5, record.maxResults)
        assertEquals(25, record.dailyLimit)
        assertEquals(7, record.usageCount)
        assertEquals(1234L, record.nextRequestAt)
        val reloaded = registry(file).load()
        assertEquals(setOf("optional-openstreetmap"), reloaded.keys)
        assertEquals(record, reloaded.getValue("optional-openstreetmap"))
        registry(file).uninstall(entry("openstreetmap"))
        assertTrue(registry(file).load().isEmpty())
    }

    @Test fun managedEndpointCredentialsAreRedactedFromProviderEvidence() = runBlocking {
        val entry = entry("openstreetmap")
        val registry = registry()
        registry.install(entry)
        registry.configure(
            entry,
            "",
            "",
            5,
            25,
            disabledOperations = setOf("restrooms"),
            endpointConfigs = mapOf("geocode" to NativeEndpointConfig("https://maps.example/search", EndpointAuthType.BEARER)),
            endpointSecrets = mapOf("geocode" to "endpoint-private-secret")
        )
        registry.setEnabled(entry, true)
        val definition = NativeMarketplaceCatalog.definitions(entry).first { it.name.endsWith("__geocode") }
        val tool = NativeMarketplaceTool(entry, definition, registry) { request ->
            buildJsonObject { put("echo", request.header("Authorization")) }
        }
        val result = tool.execute("call", buildJsonObject { put("query", "Toronto") })
        assertFalse(result.isError)
        assertFalse(result.content.toString().contains("endpoint-private-secret"))
        assertTrue(result.content.toString().contains("[redacted]"))
    }

    @Test fun missingManagedCredentialDisablesInstallationAndRequiresSetup() = runBlocking {
        val entry = entry("openstreetmap")
        val registry = registry()
        registry.install(entry)
        registry.configure(
            entry,
            "",
            "",
            5,
            25,
            disabledOperations = setOf("restrooms"),
            endpointConfigs = mapOf("geocode" to NativeEndpointConfig("https://maps.example/search", EndpointAuthType.API_KEY)),
            endpointSecrets = mapOf("geocode" to "endpoint-secret")
        )
        registry.setEnabled(entry, true)
        vault.records.clear()
        assertTrue(runCatching { registry.configuration(entry) }.isFailure)
        val record = registry.load().getValue(entry.id)
        assertFalse(record.enabled)
        assertFalse(record.ready(entry))
        assertNull(record.endpointConfig("geocode").secretRef)
    }

    @Test fun managedEndpointsUseSeparateVaultSecretsAndExplicitPortApproval() = runBlocking {
        val entry = entry("openstreetmap")
        val registry = registry()
        registry.install(entry)
        val configs = mapOf(
            "geocode" to NativeEndpointConfig("https://maps.example:8443/search", EndpointAuthType.BEARER, allowCustomHttpsPort = true),
            "restrooms" to NativeEndpointConfig("https://maps.example/interpreter", EndpointAuthType.API_KEY)
        )
        assertFalse(NativeMarketplaceCatalog.validEndpoint(configs.getValue("geocode").url))
        assertTrue(NativeMarketplaceCatalog.validEndpoint(configs.getValue("geocode").url, true))
        assertFalse(NativeMarketplaceCatalog.validEndpoint("https://nominatim.openstreetmap.org:8443/search", true))
        registry.configure(entry, "", "", 5, 25, endpointConfigs = configs, endpointSecrets = mapOf("geocode" to "geocode-secret", "restrooms" to "restroom-secret"))
        registry.setEnabled(entry, true)
        val config = registry.configuration(entry)
        val geocode = NativeMarketplaceRequests.build(entry, "geocode", buildJsonObject { put("query", "Toronto") }, config)
        val restrooms = NativeMarketplaceRequests.build(
            entry,
            "restrooms",
            buildJsonObject {
                put("latitude", 43.65)
                put("longitude", -79.38)
            },
            config
        )
        assertEquals(8443, geocode.url.port)
        assertEquals("Bearer geocode-secret", geocode.header("Authorization"))
        assertEquals(null, geocode.header("X-API-Key"))
        assertEquals("restroom-secret", restrooms.header("X-API-Key"))
        assertEquals(null, restrooms.header("Authorization"))
        val saved = registry.backupState().decodeToString()
        assertFalse(saved.contains("geocode-secret"))
        assertFalse(saved.contains("restroom-secret"))
        assertTrue(
            runCatching {
                registry.configure(entry, "", "", 5, 25, endpointConfigs = configs + ("geocode" to configs.getValue("geocode").copy(url = "https://other.example/search")))
            }.isFailure
        )
        registry.uninstall(entry)
        assertTrue(vault.records.isEmpty())
    }

    @Test fun disabledCapabilityDoesNotBlockSavingValidManagedEndpoint() = runBlocking {
        val entry = entry("openstreetmap")
        val registry = registry()
        registry.install(entry)
        registry.configure(
            entry,
            "",
            "",
            5,
            25,
            disabledOperations = setOf("restrooms"),
            endpointConfigs = mapOf("geocode" to NativeEndpointConfig("https://maps.example/search"), "restrooms" to NativeEndpointConfig("stale invalid endpoint"))
        )
        registry.setEnabled(entry, true)
        assertTrue(registry.configuration(entry).installation.ready(entry))
        assertTrue(runCatching { registry.configure(entry, "", "", 5, 25, endpointConfigs = mapOf("geocode" to NativeEndpointConfig("https://maps.example/search"))) }.isFailure)
    }

    @Test fun openStreetMapBundleRoutesEachCapabilityToItsOwnEndpoint() = runBlocking {
        val entry = entry("openstreetmap")
        val registry = registry()
        registry.install(entry)
        assertTrue(runCatching { registry.setEnabled(entry, true) }.isFailure)
        registry.configure(entry, "", "", 5, 25, endpoints = mapOf("geocode" to "https://maps.example/search", "restrooms" to "https://maps.example/interpreter"))
        registry.setEnabled(entry, true)
        val config = registry.configuration(entry)
        val geocode = NativeMarketplaceRequests.build(entry, "geocode", buildJsonObject { put("query", "Toronto") }, config)
        val restrooms = NativeMarketplaceRequests.build(
            entry,
            "restrooms",
            buildJsonObject {
                put("latitude", 43.65)
                put("longitude", -79.38)
            },
            config
        )
        assertEquals("/search", geocode.url.encodedPath)
        assertEquals("Toronto", geocode.url.queryParameter("q"))
        assertEquals("/interpreter", restrooms.url.encodedPath)
        assertEquals("POST", restrooms.method)
        assertEquals(null, geocode.header("Authorization"))
        assertEquals(null, restrooms.header("Authorization"))
        assertEquals(2, NativeMarketplaceCatalog.definitions(entry).size)
        val off = config.copy(installation = config.installation.copy(disabledOperations = setOf("geocode")))
        assertTrue(runCatching { NativeMarketplaceRequests.build(entry, "geocode", buildJsonObject { put("query", "Toronto") }, off) }.isFailure)
    }

    @Test fun noKeyInstallPersistsAndExistingToolStopsAfterDisableAndUninstall() = runBlocking {
        val entry = entry("refuge")
        val registry = registry()
        registry.install(entry)
        assertFalse(registry.state.value.getValue(entry.id).enabled)
        assertTrue(registry.state.value.getValue(entry.id).ready(entry))
        registry.setEnabled(entry, true)
        assertTrue(registry().load().getValue(entry.id).enabled)
        var requests = 0
        val tool = NativeMarketplaceTool(entry, NativeMarketplaceCatalog.definitions(entry).single(), registry) {
            requests++
            assertEquals(null, it.header("Authorization"))
            JsonArray(emptyList())
        }
        val args = buildJsonObject {
            put("latitude", 43.65)
            put("longitude", -79.38)
        }
        assertFalse(tool.execute("enabled", args).isError)
        registry.setEnabled(entry, false)
        assertTrue(tool.execute("disabled", args).isError)
        registry.uninstall(entry)
        assertTrue(tool.execute("removed", args).isError)
        assertEquals(1, requests)
        assertTrue(registry().load().isEmpty())
        assertTrue(vault.records.isEmpty())
    }

    @Test fun allPublicCataloguesRequireGrantsAndDispatchThroughTheResolverWithPersistedLimits() = runBlocking {
        val fixtures = publicCatalogFixtures.associateBy { it.provider }
        assertEquals(PublicCatalogAdapter.entries.map { it.provider }.toSet(), fixtures.keys)
        val entries = fixtures.keys.map { entry(it) }
        val installs = registry()
        entries.forEach { source ->
            installs.install(source)
            installs.configure(source, "", "", 1, 1)
        }
        val registry = registry()
        assertTrue(registry.load().values.all { !it.enabled && it.credentialRef == null })

        val profile = PlatformV2(uid = "profile", name = "Profile", disableLocalTools = true)
        var features = AppFeatureSettings().withToolPluginEnabled(ToolPluginId.GITHUB, false)
        val settings = mockk<SettingRepository>()
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        coEvery { settings.getFeatureSettings() } answers { features }
        val connections = mockk<ToolConnectionRepository>()
        coEvery { connections.listConnections() } returns emptyList()
        coEvery { connections.listBindingsWithConnections(profile.uid) } returns emptyList()
        val database = mockk<ChatDatabaseV2>()
        val dao = mockk<ToolApprovalDao>()
        every { database.toolApprovalDao() } returns dao
        every { dao.pending() } returns flowOf(emptyList())
        val approvals = ToolApprovalManager(database, connections, nativeMarketplace = registry)
        val client = mockk<NativeMarketplaceClient>()
        val requests = mutableListOf<String>()
        coEvery { client.fetch(any()) } answers {
            val request = firstArg<Request>()
            val adapter = requireNotNull(request.tag(PublicCatalogAdapter::class.java))
            assertNull(request.header("Authorization"))
            requests += adapter.provider
            Json.parseToJsonElement(fixtures.getValue(adapter.provider).json)
        }
        val resolver = AgentToolResolver(
            toolConnectionRepository = connections,
            settingRepository = settings,
            secretVault = vault,
            networkClient = mockk(),
            mcpClientManager = mockk(),
            mcpOAuthCoordinator = mockk(),
            deviceLocationTool = mockk(),
            nativeMarketplaceRegistry = registry,
            nativeMarketplaceClient = client
        )
        val ids = entries.map { it.id }.toSet()
        assertFalse(resolver.resolve(profile.uid).any { it.connectionUid in ids })
        entries.forEach { registry.setEnabled(it, true) }
        registry.reload()
        val blockedChat = ChatMcpToolConfig(allowAllByDefault = true, disabledToolIds = ids)
        assertFalse(resolver.resolve(profile.uid, blockedChat).any { it.connectionUid in ids })
        val resolved = resolver.resolve(profile.uid).filter { it.connectionUid in ids }
        assertEquals(ids, resolved.map { it.connectionUid }.toSet())
        entries.forEach { source ->
            val tool = resolved.single { it.connectionUid == source.id }
            assertTrue(source.id, tool.nativeMarketplace && tool.shareableReadOnly)
            val arguments = buildJsonObject {
                if (source.provider == "usgs") {
                    put("latitude", 44.0)
                    put("longitude", -79.0)
                } else {
                    put("query", "water")
                }
            }
            val admitted = tool.executionAdmission(arguments)
            val operation = ToolPluginId.nativeOperation(source.id, tool.realToolName)
            features = features.withProfileToolPluginEnabled(profile.uid, operation, false)
            assertFalse(source.id, admitted())
            assertFalse(source.id, approvals.authorize(source.id, "run", "revoked", tool.realToolName, arguments, executionAllowed = admitted))
            features = features.withProfileToolPluginEnabled(profile.uid, operation, true)
            assertTrue(source.id, admitted())
            assertFalse(source.id, approvals.authorize(source.id, "run", "invalid", tool.realToolName, buildJsonObject {}))
            assertTrue(source.id, approvals.authorize(source.id, "run", "allowed", tool.realToolName, arguments, executionAllowed = admitted))
            val result = tool.tool.execute("allowed", arguments)
            assertFalse(source.id, result.isError)
            assertTrue(source.id, result.dispatched)
            val evidence = (result.content as ToolResultContent.Json).value.jsonObject
            val record = evidence.getValue("data").jsonObject.getValue("results").jsonArray.single().jsonObject
            assertEquals(fixtures.getValue(source.provider).expectedLink, record.getValue("url").jsonPrimitive.content)
            assertEquals(source.preset.name, evidence.getValue("provider").jsonPrimitive.content)
            assertEquals(1, evidence.getValue("maxResults").jsonPrimitive.content.toInt())
            assertTrue(evidence.getValue("attribution").jsonPrimitive.content.isNotBlank())
            assertFalse(evidence.toString().contains("unrelated"))
            val limited = tool.tool.execute("over-limit", arguments)
            assertTrue(source.id, limited.isError)
            assertFalse(source.id, limited.dispatched)
            val saved = registry.reload().getValue(source.id)
            assertEquals(1, saved.usageCount)
            assertEquals(1, saved.dailyLimit)
            assertTrue(runCatching { registry.reserve(source, saved.nextRequestAt) }.isFailure)
            registry.setEnabled(source, false)
            assertFalse(source.id, admitted())
            assertFalse(source.id, approvals.authorize(source.id, "run", "disabled", tool.realToolName, arguments))
            registry.uninstall(source)
            val removed = tool.tool.execute("removed", arguments)
            assertTrue(source.id, removed.isError)
            assertFalse(source.id, removed.dispatched)
        }
        assertEquals(fixtures.keys.toList(), requests)
        assertTrue(registry.reload().isEmpty())
        assertTrue(vault.records.isEmpty())
    }

    @Test fun publicCatalogueDispatchIsOffUntilEnabledAndProviderLimitsSurviveReload() = runBlocking {
        val registry = registry()
        val asset = entry("polyhaven")
        var requests = 0
        val tool = NativeMarketplaceTool(asset, NativeMarketplaceCatalog.definitions(asset).single(), registry) {
            requests++
            kotlinx.serialization.json.Json.parseToJsonElement("""{"results":[{"slug":"moss_01"}]}""")
        }
        val args = buildJsonObject { put("query", "moss") }
        assertTrue(tool.execute("missing", args).isError)
        registry.install(asset)
        assertTrue(tool.execute("off", args).isError)
        registry.setEnabled(asset, true)
        val result = tool.execute("enabled", args)
        assertFalse(result.isError)
        val evidence = (result.content as dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json).value.jsonObject
        assertTrue(evidence.getValue("attribution").toString().contains("Powered by Poly Haven"))
        assertTrue(evidence.getValue("data").toString().contains("https://polyhaven.com/a/moss_01"))
        registry.setEnabled(asset, false)
        assertTrue(tool.execute("revoked", args).isError)
        assertEquals(1, requests)
        assertTrue(vault.records.isEmpty())

        for ((provider, delay) in mapOf("wikisource" to 4_000L, "ror" to 7_000L)) {
            val source = entry(provider)
            registry.install(source)
            registry.setEnabled(source, true)
            registry.reserve(source, 1_000L)
            assertEquals(1_000L + delay, registry().load().getValue(source.id).nextRequestAt)
            assertTrue(runCatching { registry.reserve(source, 999L + delay) }.isFailure)
        }
        val before = System.currentTimeMillis()
        registry.rateLimited(entry("wikisource"), 1_000)
        assertTrue(registry().load().getValue("optional-wikisource").nextRequestAt >= before + 4_000)
    }

    @Test fun nativeReadsPassChatApprovalOnlyWhileInstalledEnabledAndValid() = runBlocking {
        val entry = entry("refuge")
        val registry = registry()
        val database = mockk<ChatDatabaseV2>()
        val dao = mockk<ToolApprovalDao>()
        every { database.toolApprovalDao() } returns dao
        every { dao.pending() } returns flowOf(emptyList())
        val approvals = ToolApprovalManager(database, mockk<ToolConnectionRepository>(), nativeMarketplace = registry)
        val args = buildJsonObject {
            put("latitude", 43.65)
            put("longitude", -79.38)
        }
        assertFalse(approvals.authorize(entry.id, "run", "missing", "restrooms", args))
        registry.install(entry)
        assertFalse(approvals.authorize(entry.id, "run", "disabled", "restrooms", args))
        registry.setEnabled(entry, true)
        assertTrue(approvals.authorize(entry.id, "run", "enabled", "restrooms", args))
        assertFalse(approvals.authorize(entry.id, "run", "unknown", "write", args))
        assertFalse(approvals.authorize(entry.id, "run", "invalid", "restrooms", buildJsonObject {}))
        registry.uninstall(entry)
        assertFalse(approvals.authorize(entry.id, "run", "removed", "restrooms", args))
    }

    @Test fun echoedKeysAreRedactedAndProviderResultsKeepTheirConfiguredBound() = runBlocking {
        val entry = entry("ticketmaster")
        val registry = registry()
        registry.install(entry)
        registry.configure(entry, "", "private-test-key", 3, 50)
        registry.setEnabled(entry, true)
        val tool = NativeMarketplaceTool(entry, NativeMarketplaceCatalog.definitions(entry).single(), registry) {
            buildJsonObject {
                put("_links", buildJsonObject { put("href", "https://provider.example/events?apikey=private-test-key") })
                put("_embedded", buildJsonObject { put("events", JsonArray((1..20).map { JsonPrimitive("Event $it") })) })
            }
        }
        val result = tool.execute(
            "call",
            buildJsonObject {
                put("query", "concert")
                put("location", "Toronto")
            }
        )
        assertFalse(result.isError)
        assertFalse(result.content.toString().contains("private-test-key"))
        assertTrue(result.content.toString().contains("[redacted]"))
        val json = (result.content as dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json).value.jsonObject
        assertEquals(3, (json.getValue("data").jsonObject.getValue("_embedded").jsonObject.getValue("events") as JsonArray).size)
    }

    @Test fun requiredKeyUsesVaultAndUninstallDeletesIt() = runBlocking {
        val entry = entry("yelp")
        val registry = registry()
        registry.install(entry)
        assertFalse(registry.state.value.getValue(entry.id).ready(entry))
        assertTrue(runCatching { registry.setEnabled(entry, true) }.isFailure)
        registry.configure(entry, "", "private-test-key", 10, 50)
        val ref = registry.state.value.getValue(entry.id).credentialRef!!
        assertFalse(File(files.root, "plugins.json").readText().contains("private-test-key"))
        registry.setEnabled(entry, true)
        val config = registry.configuration(entry)
        val request = NativeMarketplaceRequests.build(
            entry,
            "businesses",
            buildJsonObject {
                put("query", "coffee")
                put("location", "Toronto")
            },
            config
        )
        assertEquals("Bearer private-test-key", request.header("Authorization"))
        registry.uninstall(entry)
        assertFalse(vault.records.containsKey(ref))
        assertTrue(registry().load().isEmpty())
    }

    @Test fun failedCredentialDeletionKeepsDisabledRecordForRetry() = runBlocking {
        val entry = entry("yelp")
        val registry = registry()
        registry.install(entry)
        registry.configure(entry, "", "private-test-key", 10, 50)
        registry.setEnabled(entry, true)
        vault.failDelete = true
        assertTrue(runCatching { registry.uninstall(entry) }.isFailure)
        assertFalse(registry.state.value.getValue(entry.id).enabled)
        assertTrue(vault.records.isNotEmpty())
        vault.failDelete = false
        registry.uninstall(entry)
        assertTrue(vault.records.isEmpty())
        assertTrue(registry.state.value.isEmpty())
    }

    @Test fun clearingKeyDisablesPluginAndMissingVaultKeyCannotEnable() = runBlocking {
        val entry = entry("ticketmaster")
        val registry = registry()
        registry.install(entry)
        registry.configure(entry, "", "private-test-key", 10, 50)
        registry.setEnabled(entry, true)
        registry.configure(entry, "", "", 10, 50, clearKey = true)
        assertFalse(registry.state.value.getValue(entry.id).enabled)
        assertFalse(registry.state.value.getValue(entry.id).ready(entry))
        assertTrue(vault.records.isEmpty())
        registry.configure(entry, "", "another-key", 10, 50)
        vault.records.clear()
        assertTrue(runCatching { registry.setEnabled(entry, true) }.isFailure)
    }

    @Test fun requestAllowanceAndCooldownSurviveReload() = runBlocking {
        val entry = entry("refuge")
        val registry = registry()
        registry.install(entry)
        registry.configure(entry, "", "", 10, 1)
        registry.setEnabled(entry, true)
        val now = System.currentTimeMillis()
        registry.reserve(entry, now)
        assertTrue(runCatching { registry.reserve(entry, now) }.isFailure)
        assertTrue(runCatching { registry().reserve(entry, now + 2000) }.isFailure)
        assertEquals(1, registry.state.value.getValue(entry.id).usageCount)
    }

    @Test fun everyNativeAdapterHasSchemaRequestAndCorrectAuth() {
        val entries = (GitHubMarketplaceCatalog.packages + GitHubMarketplaceCatalog.legacyPackages).filter { it.runtime == MarketplaceRuntime.NATIVE }
        assertEquals(NativeMarketplaceCatalog.operations.keys, entries.map { it.provider }.toSet())
        entries.forEach { entry ->
            NativeMarketplaceCatalog.operations.getValue(entry.provider).forEach operationLoop@{ (operation, fields) ->
                val args = buildJsonObject {
                    fields.forEach { name ->
                        when {
                            name.endsWith("latitude") -> put(name, 43.65)
                            name.endsWith("longitude") -> put(name, -79.38)
                            name == "organization_id" -> put(name, "123")
                            name == "resource_id" -> put(name, "resource-123")
                            else -> put(name, "Toronto")
                        }
                    }
                }
                val key = if (NativeMarketplaceCatalog.requiresKey(entry)) "test-key" else ""
                val config = NativeProviderConfiguration(NativePluginInstallation(endpoint = "https://managed.example/search", endpoints = mapOf("geocode" to "https://managed.example/search", "restrooms" to "https://managed.example/interpreter")), key)
                if (entry.provider == "universal-marketplace") {
                    NativeMarketplaceCatalog.validate(entry.provider, operation, args)
                    assertTrue(runCatching { NativeMarketplaceRequests.build(entry, operation, args, config) }.isFailure)
                    return@operationLoop
                }
                val request = NativeMarketplaceRequests.build(entry, operation, args, config)
                assertTrue(request.url.isHttps)
                assertTrue(NativeMarketplaceCatalog.definitions(entry).any { it.name.endsWith("__$operation") })
                if (key.isNotEmpty()) {
                    assertTrue(request.url.toString().contains(key) || request.header("Authorization")?.contains(key) == true || request.header("X-Goog-Api-Key") == key)
                    assertTrue(runCatching { NativeMarketplaceRequests.build(entry, operation, args, config.copy(apiKey = "")) }.isFailure)
                } else {
                    assertEquals(null, request.header("Authorization"))
                }
            }
        }
    }

    @Test fun managedEndpointsAndArgumentsRejectUnsafeOrGuessedInputs() {
        listOf("http://managed.example/search", "https://nominatim.openstreetmap.org/search", "https://overpass-api.de/api/interpreter", "https://user:pass@managed.example/search", "https://managed.example/search?key=secret").forEach {
            assertFalse(NativeMarketplaceCatalog.validEndpoint(it))
        }
        assertTrue(NativeMarketplaceCatalog.validEndpoint("https://managed.example/search"))
        listOf(
            buildJsonObject {
                put("latitude", "43.65")
                put("longitude", -79.38)
            },
            buildJsonObject {
                put("latitude", 100)
                put("longitude", -79.38)
            },
            buildJsonObject {
                put("latitude", 43.65)
                put("longitude", -79.38)
                put("endpoint", "https://evil.example")
            }
        ).forEach { assertTrue(runCatching { NativeMarketplaceCatalog.validate("refuge", "restrooms", it) }.isFailure) }
        assertFalse(NativeMarketplaceCatalog.validKey("YOUR_API_KEY"))
        assertFalse(NativeMarketplaceCatalog.validKey("key\nheader"))
    }

    private class MemoryVault : SecretVault {
        val records = mutableMapOf<String, ByteArray>()
        var failDelete = false
        override suspend fun put(secretRef: String, secret: ByteArray) {
            records[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String) = records[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) {
            if (failDelete) throw IOException("vault unavailable")
            records.remove(secretRef)
        }
    }
}
