package dev.chungjungsoo.gptmobile.data.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.chungjungsoo.gptmobile.data.database.entity.ChatAttachmentListConverter
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.model.ClientType
import java.io.File
import java.net.URLConnection

/**
 * Upgrades from the first nine conversation schemas. Without them Room refuses to open such a
 * database, so the app stops at the recovery screen with the history still on the device.
 * Every statement follows the exported schemas 1 to 10.
 */
internal object ChatDatabaseV2EarlyMigrations {
    private val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `messages_v2` ADD COLUMN `thoughts` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `messages_v2` ADD COLUMN `revisions` TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE `platform_v2` ADD COLUMN `compatible_type` TEXT NOT NULL DEFAULT '${ClientType.CUSTOM.name}'")
            db.execSQL("ALTER TABLE `platform_v2` ADD COLUMN `reasoning` INTEGER NOT NULL DEFAULT 0")
            // Schema 1 stored only the address. An unknown address keeps the generic client.
            for ((address, type) in KNOWN_ADDRESSES) {
                db.execSQL("UPDATE `platform_v2` SET `compatible_type` = '${type.name}' WHERE `api_url` LIKE '%$address%'")
            }
            db.execSQL("CREATE TABLE IF NOT EXISTS `chat_platform_model_v2` (`chat_id` INTEGER NOT NULL, `platform_uid` TEXT NOT NULL, `model` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`chat_id`, `platform_uid`), FOREIGN KEY(`chat_id`) REFERENCES `chats_v2`(`chat_id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
        }
    }

    private val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE `messages_v2_new` (`message_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `chat_id` INTEGER NOT NULL, `thoughts` TEXT NOT NULL, `content` TEXT NOT NULL, `attachments` TEXT NOT NULL, `revisions` TEXT NOT NULL, `linked_message_id` INTEGER NOT NULL, `platform_type` TEXT, `created_at` INTEGER NOT NULL, FOREIGN KEY(`chat_id`) REFERENCES `chats_v2`(`chat_id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("INSERT INTO `messages_v2_new` (`message_id`, `chat_id`, `thoughts`, `content`, `attachments`, `revisions`, `linked_message_id`, `platform_type`, `created_at`) SELECT `message_id`, `chat_id`, `thoughts`, `content`, '[]', `revisions`, `linked_message_id`, `platform_type`, `created_at` FROM `messages_v2`")
            val attachments = buildMap {
                db.query("SELECT `message_id`, `files` FROM `messages_v2` WHERE `files` NOT IN ('', '[]')").use { rows ->
                    while (rows.moveToNext()) put(rows.getLong(0), attachmentsFromPaths(rows.getString(1)))
                }
            }
            attachments.forEach { (messageId, value) ->
                db.execSQL("UPDATE `messages_v2_new` SET `attachments` = ? WHERE `message_id` = ?", arrayOf<Any>(value, messageId))
            }
            // Deleted message numbers stay retired, so an old link cannot point at a new message.
            db.execSQL("DELETE FROM `sqlite_sequence` WHERE `name` = 'messages_v2_new'")
            db.execSQL("INSERT INTO `sqlite_sequence` (`name`, `seq`) SELECT 'messages_v2_new', `seq` FROM `sqlite_sequence` WHERE `name` = 'messages_v2'")
            db.execSQL("DROP TABLE `messages_v2`")
            db.execSQL("ALTER TABLE `messages_v2_new` RENAME TO `messages_v2`")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_v2_chat_id` ON `messages_v2` (`chat_id`)")
        }
    }

    private val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `messages_v2` ADD COLUMN `active_revision_index` INTEGER NOT NULL DEFAULT -1")
        }
    }

    private val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (category in listOf("harassment", "hate_speech", "sexually_explicit", "dangerous_content")) {
                db.execSQL("ALTER TABLE `platform_v2` ADD COLUMN `${category}_safety_threshold` TEXT NOT NULL DEFAULT 'BLOCK_NONE'")
            }
        }
    }

    /** The exported schemas 5 and 6 hold the same tables. */
    private val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) = Unit
    }

    private val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `messages_v2` ADD COLUMN `current_run_id` TEXT")
            db.execSQL("ALTER TABLE `platform_v2` ADD COLUMN `secret_ref` TEXT")
            db.execSQL("CREATE TABLE IF NOT EXISTS `tool_connections` (`connection_uid` TEXT NOT NULL, `name` TEXT NOT NULL, `alias` TEXT NOT NULL, `type` TEXT NOT NULL, `endpoint_url` TEXT, `auth_type` TEXT NOT NULL, `secret_ref` TEXT, `oauth_client_id` TEXT, `allow_cleartext` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`connection_uid`))")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tool_connections_alias` ON `tool_connections` (`alias`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `agent_tool_bindings` (`binding_uid` TEXT NOT NULL, `profile_uid` TEXT NOT NULL, `connection_uid` TEXT, `tool_name` TEXT NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`binding_uid`), FOREIGN KEY(`connection_uid`) REFERENCES `tool_connections`(`connection_uid`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_tool_bindings_profile_uid` ON `agent_tool_bindings` (`profile_uid`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_tool_bindings_connection_uid` ON `agent_tool_bindings` (`connection_uid`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_agent_tool_bindings_profile_uid_connection_uid_tool_name` ON `agent_tool_bindings` (`profile_uid`, `connection_uid`, `tool_name`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `agent_runs` (`run_id` TEXT NOT NULL, `chat_id` INTEGER NOT NULL, `user_message_id` INTEGER NOT NULL, `assistant_message_id` INTEGER NOT NULL, `profile_uid` TEXT NOT NULL, `provider_snapshot` TEXT NOT NULL, `model_snapshot` TEXT NOT NULL, `status` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `started_at` INTEGER, `completed_at` INTEGER, `terminal_error` TEXT, PRIMARY KEY(`run_id`), FOREIGN KEY(`chat_id`) REFERENCES `chats_v2`(`chat_id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`user_message_id`) REFERENCES `messages_v2`(`message_id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`assistant_message_id`) REFERENCES `messages_v2`(`message_id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            for (column in listOf("chat_id", "user_message_id", "assistant_message_id", "status")) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_runs_$column` ON `agent_runs` (`$column`)")
            }
            db.execSQL("CREATE TABLE IF NOT EXISTS `tool_events` (`event_id` TEXT NOT NULL, `run_id` TEXT NOT NULL, `sequence` INTEGER NOT NULL, `call_id` TEXT NOT NULL, `connection_uid_snapshot` TEXT, `connection_name_snapshot` TEXT, `tool_name` TEXT NOT NULL, `model_tool_name` TEXT NOT NULL, `arguments` TEXT NOT NULL, `result` TEXT, `result_type` TEXT, `status` TEXT NOT NULL, `is_error` INTEGER NOT NULL, `started_at` INTEGER, `completed_at` INTEGER, `error` TEXT, PRIMARY KEY(`event_id`), FOREIGN KEY(`run_id`) REFERENCES `agent_runs`(`run_id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_tool_events_run_id` ON `tool_events` (`run_id`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tool_events_run_id_sequence` ON `tool_events` (`run_id`, `sequence`)")
        }
    }

    private val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `messages_v2` ADD COLUMN `timeline` TEXT NOT NULL DEFAULT '[]'")
        }
    }

    private val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `local_models` (`catalog_entry_id` TEXT NOT NULL, `commit_hash` TEXT NOT NULL, `file_name` TEXT NOT NULL, `relative_directory` TEXT NOT NULL, `total_bytes` INTEGER NOT NULL, `status` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`catalog_entry_id`))")
        }
    }

    private val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `platform_v2` ADD COLUMN `top_k` INTEGER")
            db.execSQL("ALTER TABLE `platform_v2` ADD COLUMN `max_tokens` INTEGER")
            db.execSQL("ALTER TABLE `platform_v2` ADD COLUMN `accelerator` TEXT")
        }
    }

    val ALL: Array<Migration> = arrayOf(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4,
        MIGRATION_4_5,
        MIGRATION_5_6,
        MIGRATION_6_7,
        MIGRATION_7_8,
        MIGRATION_8_9,
        MIGRATION_9_10
    )

    private val KNOWN_ADDRESSES = listOf(
        "api.openai.com" to ClientType.OPENAI,
        "api.anthropic.com" to ClientType.ANTHROPIC,
        "generativelanguage.googleapis.com" to ClientType.GOOGLE,
        "api.groq.com" to ClientType.GROQ,
        "openrouter.ai" to ClientType.OPENROUTER,
        ":11434" to ClientType.OLLAMA
    )

    /** The old column held comma-separated paths. The original files stay where they are. */
    private fun attachmentsFromPaths(paths: String): String = ChatAttachmentListConverter().fromList(
        paths.split(',').map(String::trim).filter(String::isNotEmpty).map { path ->
            ChatAttachment(
                localFilePath = path,
                preparedFilePath = path,
                displayName = File(path).name,
                mimeType = URLConnection.guessContentTypeFromName(path) ?: "application/octet-stream",
                sizeBytes = File(path).length()
            )
        }
    )
}
