package dev.chungjungsoo.gptmobile.data.backup

import androidx.room.withTransaction
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.LocalModel
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

/** Decode/authenticate first, then migrate in an isolated current-schema snapshot. */
internal object LegacyBackupConverter {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    // A pre-portability GitHub account must always be linked again on this device.
    private fun credential(item: ToolConnectionWithCredential): String? = item.credentialPlaintext?.takeIf {
        it.isNotBlank() &&
            item.connection.type != "GITHUB" &&
            !item.connection.marketplaceProviderId.orEmpty().contains("github", true) &&
            ToolServiceCatalog.forConnection(item.connection).id != ToolPluginId.GITHUB
    }

    /** Decoded input shared by preview and conversion. Preview never needs a live database copy. */
    class Payload(
        val config: ConfigBackupPayload = ConfigBackupPayload(),
        val history: DatabaseBackupPayload = DatabaseBackupPayload(),
        val favoriteIds: List<Int>? = null,
        private val favoriteMessages: List<FavoriteItemBackupDto> = emptyList(),
        val skippedChatCount: Int = 0
    ) {
        val available = CompleteBackupSelection(
            buildSet {
                if (history.chatRooms.isNotEmpty() || !favoriteIds.isNullOrEmpty()) add(CompleteBackupSection.CONVERSATIONS)
                if (config.platforms.isNotEmpty()) add(CompleteBackupSection.PLATFORMS)
                if (config.toolConnections.isNotEmpty() ||
                    config.agentToolBindings.isNotEmpty() ||
                    history.marketplaceSearches.isNotEmpty() ||
                    history.marketplaceBookmarks.isNotEmpty()
                ) {
                    add(CompleteBackupSection.TOOLS)
                }
                if (config.platforms.any { !it.token.isNullOrBlank() } ||
                    config.toolConnections.any { credential(it) != null }
                ) {
                    add(CompleteBackupSection.CREDENTIALS)
                }
                if (config.uiPreferences != null ||
                    config.theme != null ||
                    config.favoriteGroups.isNotEmpty() ||
                    config.messageGroups.isNotEmpty() ||
                    history.favoriteGroups.isNotEmpty() ||
                    history.messageGroups.isNotEmpty()
                ) {
                    add(CompleteBackupSection.SETTINGS)
                }
            }
        )

        // Profiles, tools and preferences merge into existing data. History replaces its
        // section, while favourites-only imports update matching live rows in place.
        val snapshotSelection = CompleteBackupSelection(available.sections - CompleteBackupSection.CONVERSATIONS)

        suspend fun matchFavorites(database: ChatDatabaseV2, checkActive: () -> Unit = {}): Payload {
            val ids = favoriteIds ?: return this
            val saved = favoriteMessages.associateBy { it.messageId }
            val matched = ids.filterTo(linkedSetOf()) { id ->
                checkActive()
                val existing = database.messageDao().message(id) ?: return@filterTo false
                val expected = saved[id] ?: return@filterTo saved.isEmpty()
                existing.chatId == expected.chatId && existing.content == expected.content && existing.platformType == expected.platformType
            }
            require(ids.isEmpty() || matched.isNotEmpty()) { "No saved replies matched this favourites backup. Your data is unchanged." }
            return Payload(
                config = config.copy(messageGroups = config.messageGroups.filterKeys { it in matched }),
                favoriteIds = matched.toList(),
                favoriteMessages = favoriteMessages
            )
        }
    }

    fun decode(input: InputStream, type: Int, password: String?): Payload = when (type) {
        1 -> {
            val data = AppBackupCrypto.decryptConfig(input, password)
            require(data.version in 1..2) { "This configuration backup requires a newer app." }
            Payload(config = data)
        }

        2 -> {
            val data = AppBackupCrypto.decryptDatabase(input, password)
            require(data.version in 1..2) { "This conversation backup requires a newer app." }
            historyPayload(data)
        }

        3 -> {
            val data = AppBackupCrypto.decryptUserBackup(input, password)
            require(data.version in 1..UserBackupData.BACKUP_VERSION) { "This user backup requires a newer app." }
            historyPayload(
                DatabaseBackupPayload(
                    chatRooms = data.chatRooms,
                    messages = data.messages,
                    chatPlatformModels = data.models,
                    favoriteGroups = data.favoriteGroups,
                    messageGroups = data.messageGroups,
                    marketplaceSearches = data.marketplaceSearches,
                    marketplaceBookmarks = data.marketplaceBookmarks,
                    conversationFolders = data.conversationFolders,
                    conversationFolderMembers = data.conversationFolderMembers
                ),
                userConfig = ConfigBackupPayload(
                    platforms = data.platforms,
                    toolConnections = data.toolConnections.map { ToolConnectionWithCredential(it) }
                )
            )
        }

        4 -> {
            val data = AppBackupCrypto.decryptFavorites(input, password)
            require(data.version == 1) { "This favorites backup requires a newer app." }
            Payload(
                config = ConfigBackupPayload(favoriteGroups = data.favoriteGroups, messageGroups = data.messageGroups),
                favoriteIds = data.favoriteIds.filter { it > 0 }.distinct(),
                favoriteMessages = data.favoriteMessages
            )
        }

        else -> error("Unsupported legacy backup type.")
    }

    // Original UserBackupManager wrote a complete JSON envelope with encodeDefaults,
    // optionally wrapped in GZIP. All top-level keys are required, unlike modern DTOs.
    @Serializable
    private class OriginalUserBackup(
        val version: Int,
        val exportedAt: Long,
        val chatRooms: List<ChatRoomV2>,
        val messages: List<MessageV2>,
        val platforms: List<PlatformV2>,
        val models: List<ChatPlatformModelV2>,
        val toolConnections: List<ToolConnection>,
        val localModels: List<LocalModel>
    )

    fun isPlainUserBackup(header: ByteArray): Boolean {
        if (header.size >= 2 && header[0] == 0x1f.toByte() && header[1] == 0x8b.toByte()) return true
        // Text editors and some older exporters write a UTF-8 signature or indentation.
        val start = header.decodeToString().removePrefix("\uFEFF").trimStart(' ', '\t', '\r', '\n')
        return header.isNotEmpty() && (start.isEmpty() || start.startsWith('{'))
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun decodePlainUserBackup(input: InputStream, maxBytes: Int = 128 * 1024 * 1024): Payload {
        val source = input.buffered()
        source.mark(2)
        val gzip = source.read() == 0x1f && source.read() == 0x8b
        source.reset()
        val bounded = LimitedInput(source, maxBytes)
        val gzipStream = if (gzip) GZIPInputStream(bounded) else null
        val body = if (gzipStream != null) LimitedInput(gzipStream, maxBytes) else bounded
        val data = try {
            val text = body.buffered()
            text.mark(3)
            if (text.read() != 0xef || text.read() != 0xbb || text.read() != 0xbf) text.reset()
            // Keep the required envelope. Old row types can have retired fields or omit nullable ones.
            json.decodeFromStream<OriginalUserBackup>(text)
        } catch (_: SerializationException) {
            // A serializer error can include the source text, including old tokens.
            error("This file is not a complete original Nexus AI backup.")
        } finally {
            gzipStream?.close()
        }
        require(data.version == 1 && data.exportedAt > 0L) { "Unsupported original user backup." }
        // These files have no authenticated credential storage. Require fresh authorization
        // on this device, including for endpoints that previously carried URL parameters.
        fun endpoint(value: String?): String? = value?.takeUnless { '@' in it || '?' in it || '#' in it || "__vault__" in it }
        val config = ConfigBackupPayload(
            platforms = data.platforms.map {
                it.copy(enabled = false, token = null, secretRef = null, providerConnectionUid = null, apiUrl = endpoint(it.apiUrl).orEmpty(), batchApiUrl = null)
            },
            toolConnections = data.toolConnections.map {
                ToolConnectionWithCredential(
                    it.copy(
                        secretRef = null,
                        oauthClientId = null,
                        endpointUrl = endpoint(it.endpointUrl),
                        allowCleartext = false,
                        toolPolicy = "READ_ONLY",
                        approvedReadTools = "",
                        marketplaceOrigin = "MANUAL",
                        marketplaceProviderId = null,
                        marketplaceInstallationId = null
                    )
                )
            }
        )
        return historyPayload(
            DatabaseBackupPayload(chatRooms = data.chatRooms, messages = data.messages, chatPlatformModels = data.models),
            userConfig = config
        )
    }

    /** Limit both source and expanded bytes, keeping the caller's stream open for its final EOF check. */
    private class LimitedInput(input: InputStream, private var left: Int) : FilterInputStream(input) {
        override fun read(): Int = super.read().also { if (it >= 0) consume(1) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, minOf(length, left.coerceAtLeast(1))).also { if (it > 0) consume(it) }

        private fun consume(count: Int) {
            require(count <= left) { "This original backup exceeds the restore size limit." }
            left -= count
        }

        override fun close() = Unit
    }

    private fun historyPayload(history: DatabaseBackupPayload, userConfig: ConfigBackupPayload? = null): Payload {
        val roomIds = hashSetOf<Int>()
        val skipped = hashSetOf<Int>()
        history.chatRooms.forEach { room ->
            require(room.id > 0 && roomIds.add(room.id)) { "Legacy backup has invalid conversation IDs." }
            if (room.isTemporary) skipped.add(room.id)
        }
        // UserBackupManager exported only unarchived rooms but all messages, and
        // could export model choices even when history was off. Never associate
        // these records with unrelated rooms on the receiving device.
        fun checkOwner(id: Int) {
            require(id > 0 && (userConfig != null || id in roomIds)) { "Legacy backup has an incomplete conversation." }
            if (id !in roomIds) skipped.add(id)
        }
        val messageIds = hashSetOf<Int>()
        history.messages.forEach {
            require(it.id > 0 && messageIds.add(it.id)) { "Legacy backup has invalid message IDs." }
            checkOwner(it.chatId)
        }
        history.chatPlatformModels.forEach { checkOwner(it.chatId) }
        history.conversationFolderMembers.forEach { checkOwner(it.chatId) }
        history.replyPublications.forEach { checkOwner(it.chatId) }
        val filtered = if (skipped.isEmpty()) {
            history
        } else {
            val groups = history.messageGroups.toMutableMap()
            history.copy(
                chatRooms = history.chatRooms.filterNot { it.id in skipped },
                messages = history.messages.filterNot {
                    val skip = it.chatId in skipped
                    if (skip) groups.remove(it.id)
                    skip
                },
                messageGroups = groups,
                chatPlatformModels = history.chatPlatformModels.filterNot { it.chatId in skipped },
                conversationFolderMembers = history.conversationFolderMembers.filterNot { it.chatId in skipped },
                replyPublications = history.replyPublications.filterNot { it.chatId in skipped }
            )
        }
        return Payload(userConfig ?: ConfigBackupPayload(), filtered, skippedChatCount = skipped.size)
    }

    suspend fun convert(
        payload: Payload,
        snapshot: ChatDatabaseV2,
        currentPreferences: Map<String, BackupValue>,
        currentShared: Map<String, Map<String, BackupValue>>,
        currentSecrets: Map<String, String>,
        requested: CompleteBackupSelection = payload.available,
        checkActive: () -> Unit = {}
    ): CompleteBackupManifest {
        val selection = CompleteBackupSelection(payload.available.sections.intersect(requested.normalized().sections))
        require(selection.sections.isNotEmpty()) { "This backup has no supported data to restore." }
        val values = currentPreferences.toMutableMap()
        val secrets = mutableMapOf<String, String>()
        val config = payload.config
        val history = payload.history
        val includeSettings = selection.includes(CompleteBackupSection.SETTINGS)
        val includeCredentials = selection.includes(CompleteBackupSection.CREDENTIALS)
        val includeTools = selection.includes(CompleteBackupSection.TOOLS)
        val includeProfiles = selection.includes(CompleteBackupSection.PLATFORMS)
        val groups = history.favoriteGroups.ifEmpty { config.favoriteGroups }
        val messageGroups = history.messageGroups.ifEmpty { config.messageGroups }
        if (includeSettings && groups.isNotEmpty()) {
            val previous = if (payload.favoriteIds != null) values["favorite_groups_json"]?.value?.takeIf(String::isNotBlank)?.let { json.decodeFromString<List<String>>(it) } else null
            values["favorite_groups_json"] = BackupValue("string", json.encodeToString((previous.orEmpty() + groups).distinct()))
        }
        if (includeSettings && messageGroups.isNotEmpty()) {
            val previous = if (payload.favoriteIds != null) values["favorite_message_groups_json"]?.value?.takeIf(String::isNotBlank)?.let { json.decodeFromString<Map<Int, String>>(it) } else null
            values["favorite_message_groups_json"] = BackupValue("string", json.encodeToString(previous.orEmpty() + messageGroups))
        }
        fun secured(platform: PlatformV2): PlatformV2 {
            val token = platform.token?.takeIf { includeCredentials && it.isNotBlank() } ?: return platform.copy(token = null, secretRef = null)
            val reference = platform.secretRef ?: "platform_${platform.uid}"
            secrets[reference] = Base64.getEncoder().encodeToString(token.toByteArray())
            return platform.copy(token = null, secretRef = reference)
        }

        snapshot.withTransaction {
            config.platforms.forEach { platform ->
                val profile = secured(platform)
                if (!includeProfiles) return@forEach
                val previous = snapshot.platformDao().getPlatformByUid(profile.uid)
                val incoming = profile.copy(id = previous?.id ?: 0)
                if (previous == null) snapshot.platformDao().addPlatform(incoming) else snapshot.platformDao().editPlatform(incoming)
            }
            config.toolConnections.forEach { item ->
                val reference = item.connection.secretRef ?: "connection_${item.connection.connectionUid}"
                val token = if (includeCredentials) credential(item) else null
                if (token != null) secrets[reference] = Base64.getEncoder().encodeToString(token.toByteArray())
                if (includeTools) snapshot.toolConnectionDao().upsertConnection(item.connection.copy(secretRef = reference.takeIf { token != null }))
            }
            if (includeTools) {
                config.agentToolBindings.forEach { snapshot.toolConnectionDao().insertBinding(it) }
                history.marketplaceSearches.forEach { snapshot.marketplaceSavesDao().save(it) }
                history.marketplaceBookmarks.forEach { snapshot.marketplaceSavesDao().save(it) }
            }
            if (selection.includes(CompleteBackupSection.CONVERSATIONS)) {
                history.chatRooms.forEach {
                    checkActive()
                    snapshot.chatRoomDao().addChatRoom(it.copy(draftAttachments = "[]", lastShareToken = null))
                }
                // Bound the number of duplicate message objects and allow cancellation between batches.
                for (start in history.messages.indices step 128) {
                    currentCoroutineContext().ensureActive()
                    checkActive()
                    val batch = history.messages.subList(start, minOf(start + 128, history.messages.size))
                    snapshot.messageDao().insertMessageList(
                        batch.map { message ->
                            val portable = CombinedDocuments.inlinePortable(message)
                            portable.copy(
                                attachments = emptyList(),
                                currentRunId = null,
                                revisions = portable.revisions.map { it.copy(runId = null) }
                            )
                        }
                    )
                }
                if (history.chatPlatformModels.isNotEmpty()) snapshot.chatPlatformModelDao().upsertAll(*history.chatPlatformModels.toTypedArray())
                if (history.replyPublications.isNotEmpty()) snapshot.replyPublicationDao().restore(history.replyPublications)
                history.conversationFolders.forEach { snapshot.conversationFolderDao().restoreFolder(it) }
                history.conversationFolderMembers.forEach { snapshot.conversationFolderDao().move(it) }
            }
            CompleteBackupDatabase.retainSections(snapshot.openHelper.writableDatabase, selection)
        }

        val ui = config.uiPreferences
        val theme = config.theme
        if (includeSettings && (ui != null || theme != null)) {
            values["theme_mode"] = BackupValue("int", (ui?.themeMode ?: theme!!.themeMode).toString())
            val dynamicTheme = if (ui?.dynamicTheme ?: theme!!.dynamicTheme) DynamicTheme.ON else DynamicTheme.OFF
            values["dynamic_mode"] = BackupValue("int", dynamicTheme.ordinal.toString())
            (if (ui != null) ui.customPrimaryArgb else theme?.customPrimaryArgb)?.let { values["custom_primary_argb"] = BackupValue("long", it.toString()) }
            (if (ui != null) ui.customPalette else theme?.customPalette)?.let { values["custom_theme_palette"] = BackupValue("string", json.encodeToString(it)) }
            val savedProfiles = if (ui != null) ui.savedProfiles else theme!!.savedProfiles
            val activeProfileId = if (ui != null) ui.activeProfileId else theme!!.activeProfileId
            values["saved_theme_profiles"] = BackupValue("string", json.encodeToString(savedProfiles))
            activeProfileId?.let { values["active_theme_profile_id"] = BackupValue("string", it) }
            values["overlay_material"] = BackupValue("string", if (ui != null) ui.overlayMaterial else theme!!.overlayMaterial)
            values["overlay_blur"] = BackupValue("string", if (ui != null) ui.overlayBlur else theme!!.overlayBlur)
            values["accessibility_text_scale"] = BackupValue("float", (if (ui != null) ui.textScale else theme!!.textScale).toString())
            values["adaptive_answer_text"] = BackupValue("boolean", (if (ui != null) ui.adaptiveAnswerText else theme!!.adaptiveAnswerText).toString())
            values["accessibility_haptics"] = BackupValue("boolean", (if (ui != null) ui.hapticsEnabled else theme!!.hapticsEnabled).toString())
            values["accessibility_haptic_strength"] = BackupValue("float", (if (ui != null) ui.hapticStrength else theme!!.hapticStrength).toString())
            values["theme_history"] = BackupValue("string", json.encodeToString(if (ui != null) ui.themeHistory else theme!!.themeHistory))
            ui?.let {
                values["debug_mode"] = BackupValue("boolean", it.debugMode.toString())
                values["local_runtime_backend"] = BackupValue("string", it.localRuntimeBackend)
            }
        }
        return CompleteBackupManifest(
            preferences = if (selection.includes(CompleteBackupSection.SETTINGS)) values else emptyMap(),
            sharedPreferences = if (selection.includes(CompleteBackupSection.SETTINGS)) currentShared else emptyMap(),
            secrets = if (includeCredentials) currentSecrets + secrets else emptyMap(),
            sections = selection.sections.mapTo(linkedSetOf()) { it.name }
        )
    }

    fun upgrade(manifest: CompleteBackupManifest): CompleteBackupManifest {
        if (manifest.version == CURRENT_VERSION) return manifest
        val sections = buildSet {
            // Original complete backups predate the section picker. Infer only data that
            // existed in those releases, never today's entire set of replacement targets.
            val implicit = manifest.sections.isEmpty()
            if (implicit) {
                if ("database.sqlite" in manifest.files) {
                    add(CompleteBackupSection.CONVERSATIONS)
                    add(CompleteBackupSection.PLATFORMS)
                    add(CompleteBackupSection.TOOLS)
                    add(CompleteBackupSection.AGENT_HISTORY)
                }
                if (manifest.preferences.isNotEmpty() || manifest.sharedPreferences.isNotEmpty()) add(CompleteBackupSection.SETTINGS)
                if (manifest.secrets.isNotEmpty()) add(CompleteBackupSection.CREDENTIALS)
            }
            if (implicit || "app_files" in manifest.sections) {
                val assets = manifest.files.keys.filter { it.startsWith("internal/") || it.startsWith("external/") }
                if (assets.any { it.substringAfter('/').startsWith("models/") }) add(CompleteBackupSection.LOCAL_MODELS)
                if (assets.any { !it.substringAfter('/').startsWith("models/") }) add(CompleteBackupSection.ATTACHMENTS)
            }
            manifest.sections.forEach { section ->
                when (section) {
                    "database" -> addAll(listOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.PLATFORMS, CompleteBackupSection.TOOLS, CompleteBackupSection.LOCAL_MODELS, CompleteBackupSection.AGENT_HISTORY, CompleteBackupSection.STATISTICS))
                    "settings" -> add(CompleteBackupSection.SETTINGS)
                    "credentials" -> add(CompleteBackupSection.CREDENTIALS)
                    "app_files" -> Unit
                    else -> CompleteBackupSection.entries.firstOrNull { it.name == section }?.let(::add)
                }
            }
        }
        require(sections.isNotEmpty()) { "This backup has no supported sections. Update the app or choose another backup." }
        return manifest.copy(version = CURRENT_VERSION, sections = CompleteBackupSelection(sections).normalized().sections.mapTo(linkedSetOf()) { it.name })
    }

    const val CURRENT_VERSION = 5
}
