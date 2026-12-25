package dev.chungjungsoo.gptmobile.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.chungjungsoo.gptmobile.data.conversation.ConversationTitleSummarizer
import dev.chungjungsoo.gptmobile.data.network.GoogleAPI
import dev.chungjungsoo.gptmobile.data.network.GroqAPI
import dev.chungjungsoo.gptmobile.data.network.OpenAIAPI
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.ChatRepositoryImpl
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ChatRepositoryModule {

    @Provides
    @Singleton
    fun provideConversationTitleSummarizer(
        openAIAPI: OpenAIAPI,
        groqAPI: GroqAPI,
        googleAPI: GoogleAPI
    ): ConversationTitleSummarizer = ConversationTitleSummarizer(
        openAIAPI = openAIAPI,
        groqAPI = groqAPI,
        googleAPI = googleAPI
    )

    // ChatRepositoryImpl is injected directly. A hand-written copy of its constructor
    // compiled even when a dependency was missing, and left that feature switched off.
    @Provides
    @Singleton
    fun provideChatRepository(repository: ChatRepositoryImpl): ChatRepository = repository
}
