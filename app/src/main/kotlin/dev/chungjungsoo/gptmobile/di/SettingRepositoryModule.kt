package dev.chungjungsoo.gptmobile.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.chungjungsoo.gptmobile.data.database.dao.ChatPlatformModelV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.PlatformV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.ProviderConnectionDao
import dev.chungjungsoo.gptmobile.data.datastore.SettingDataSource
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepositoryImpl
import dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SettingRepositoryModule {

    @Provides
    @Singleton
    fun provideSecretVault(androidSecretVault: AndroidSecretVault): SecretVault = androidSecretVault

    @Provides
    @Singleton
    fun provideSettingRepository(
        settingDataSource: SettingDataSource,
        platformV2Dao: PlatformV2Dao,
        providerConnectionDao: ProviderConnectionDao,
        chatPlatformModelV2Dao: ChatPlatformModelV2Dao,
        secretVault: SecretVault,
        providerActivation: dev.chungjungsoo.gptmobile.data.permissions.ProviderActivationStore,
        personalToolConsent: dev.chungjungsoo.gptmobile.data.permissions.FreeModelToolConsentStore,
        profileToolRegistry: dev.chungjungsoo.gptmobile.data.agent.tool.ProfileToolRegistry
    ): SettingRepository = SettingRepositoryImpl(
        settingDataSource,
        platformV2Dao,
        providerConnectionDao,
        chatPlatformModelV2Dao,
        secretVault,
        providerActivation = providerActivation,
        personalToolConsent = personalToolConsent,
        profileToolRegistry = profileToolRegistry
    )
}
