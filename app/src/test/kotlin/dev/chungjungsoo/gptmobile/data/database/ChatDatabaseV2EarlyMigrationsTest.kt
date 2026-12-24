package dev.chungjungsoo.gptmobile.data.database

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.model.ClientType
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ChatDatabaseV2EarlyMigrationsTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun createFromExportedSchema(name: String, version: Int) {
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            val schema = File(System.getProperty("room.schemas"), "dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2/$version.json").readText()
            Json.parseToJsonElement(schema).jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.forEach { entry ->
                val entity = entry.jsonObject
                val table = entity.getValue("tableName").jsonPrimitive.content
                val statements = listOf(entity) + entity["indices"]?.jsonArray.orEmpty().map { it.jsonObject }
                statements.forEach { old.execSQL(it.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            old.execSQL("INSERT INTO chats_v2(chat_id,title,enabled_platform,created_at,updated_at) VALUES(1,'preserved','profile',1,1)")
            old.insertWithRequiredColumns(
                "platform_v2",
                mapOf("platform_id" to 1, "uid" to "profile", "name" to "Preserved", "compatible_type" to "ANTHROPIC", "enabled" to 1, "api_url" to "https://api.anthropic.com/", "token" to "fixture-token", "model" to "model", "stream" to 1, "reasoning" to 0, "timeout" to 60)
            )
            for ((id, content) in listOf(1 to "question", 2 to "answer")) {
                old.insertWithRequiredColumns(
                    "messages_v2",
                    mapOf("message_id" to id, "chat_id" to 1, "thoughts" to "", "content" to content, "files" to if (id == 1) "/files/photo.png,/files/notes.txt" else "", "attachments" to "[]", "revisions" to "[]", "active_revision_index" to -1, "linked_message_id" to id - 1, "platform_type" to if (id == 2) "profile" else null, "created_at" to id, "timeline" to "[]")
                )
            }
            old.execSQL("UPDATE sqlite_sequence SET seq = 100 WHERE name = 'messages_v2'")
            old.version = version
        }
    }

    private fun SQLiteDatabase.insertWithRequiredColumns(table: String, values: Map<String, Any?>) {
        val columns = rawQuery("PRAGMA table_info($table)", null).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getString(1)) } }
        val present = values.filterKeys(columns::contains)
        execSQL("INSERT INTO $table(${present.keys.joinToString()}) VALUES(${present.keys.joinToString { "?" }})", present.values.toTypedArray())
    }

    @Test fun everyEarlyConversationDatabaseOpensWithItsHistory() = runBlocking {
        for (version in 1..9) {
            val name = "early-migration-$version.db"
            createFromExportedSchema(name, version)
            // Room compares the migrated tables with the current entities when it opens the file.
            val database = Room.databaseBuilder(context, ChatDatabaseV2::class.java, name).addMigrations(*ChatDatabaseV2Migrations.ALL_MIGRATIONS).build()
            try {
                val messages = database.messageDao().loadMessages(1)
                assertEquals("from v$version", listOf("question", "answer"), messages.map { it.content })
                assertEquals("from v$version", if (version <= 2) listOf("/files/photo.png", "/files/notes.txt") else emptyList(), messages.first().attachments.map { it.localFilePath })
                assertEquals("from v$version", listOf("preserved"), database.chatRoomDao().getChatRooms().map { it.title })
                val profile = requireNotNull(database.platformDao().getPlatformByUid("profile"))
                assertEquals("from v$version", ClientType.ANTHROPIC, profile.compatibleType)
                assertEquals("from v$version", "fixture-token", profile.token)
                val next = database.agentPersistenceDao().insertMessage(dev.chungjungsoo.gptmobile.data.database.entity.MessageV2(chatId = 1, content = "next", platformType = null))
                assertTrue("from v$version", next > 100)
            } finally {
                database.close()
                context.deleteDatabase(name)
            }
        }
    }
}
