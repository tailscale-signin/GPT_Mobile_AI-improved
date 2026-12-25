package dev.chungjungsoo.gptmobile.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2Migrations
import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
import dev.chungjungsoo.gptmobile.data.database.dao.ChatPlatformModelV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.LocalModelDao
import dev.chungjungsoo.gptmobile.data.database.dao.MessageV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.OpenRouterBatchCacheDao
import dev.chungjungsoo.gptmobile.data.database.dao.PlatformV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.ProviderConnectionDao
import dev.chungjungsoo.gptmobile.data.database.dao.ToolConnectionDao
import dev.chungjungsoo.gptmobile.data.queue.PendingPromptDao
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ChatDatabaseV2 = Room
        .databaseBuilder(
            context,
            ChatDatabaseV2::class.java,
            "chat_database_v2"
        )
        .openHelperFactory(dev.chungjungsoo.gptmobile.data.security.EncryptedChatDatabase(context))
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .addMigrations(*ChatDatabaseV2Migrations.ALL_MIGRATIONS)
        .addCallback(dev.chungjungsoo.gptmobile.data.database.RunPolicySnapshotDatabase.callback)
        .addCallback(dev.chungjungsoo.gptmobile.data.database.AgentToolBindingDatabase.callback)
        .addCallback(dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchDatabase.callback)
        .build()

    @Provides
    fun provideChatRoomDao(database: ChatDatabaseV2): ChatRoomV2Dao = database.chatRoomDao()

    @Provides
    fun provideMessageDao(database: ChatDatabaseV2): MessageV2Dao = database.messageDao()

    @Provides
    fun providePlatformDao(database: ChatDatabaseV2): PlatformV2Dao = database.platformDao()

    @Provides
    fun provideProviderConnectionDao(database: ChatDatabaseV2): ProviderConnectionDao =
        database.providerConnectionDao()

    @Provides
    fun provideChatPlatformModelDao(database: ChatDatabaseV2): ChatPlatformModelV2Dao = database.chatPlatformModelDao()

    @Provides
    fun provideAgentRunDao(database: ChatDatabaseV2): AgentRunDao = database.agentRunDao()

    @Provides
    fun provideAgentPersistenceDao(database: ChatDatabaseV2): AgentPersistenceDao = database.agentPersistenceDao()

    @Provides
    fun provideToolConnectionDao(database: ChatDatabaseV2): ToolConnectionDao = database.toolConnectionDao()

    @Provides
    fun provideLocalModelDao(database: ChatDatabaseV2): LocalModelDao = database.localModelDao()

    @Provides
    fun provideOpenRouterBatchCacheDao(database: ChatDatabaseV2): OpenRouterBatchCacheDao = database.openRouterBatchCacheDao()

    @Provides
    fun providePendingPromptDao(database: ChatDatabaseV2): PendingPromptDao = database.pendingPromptDao()
}
