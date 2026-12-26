package dev.chungjungsoo.gptmobile.data.localmodel

import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
class PendingLocalPlatformActivator(
    private val localModelRepository: LocalModelRepository,
    private val settingRepository: SettingRepository,
    private val scope: CoroutineScope,
    private val requested: (PlatformV2) -> Boolean = PendingLocalActivation::requested,
    private val available: () -> Boolean = { RuntimePlugin.LOCAL.available }
) {
    @Inject
    constructor(
        localModelRepository: LocalModelRepository,
        settingRepository: SettingRepository
    ) : this(
        localModelRepository,
        settingRepository,
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    private val started = AtomicBoolean(false)
    private val lock = Mutex()
    private val refresh = MutableStateFlow(0L)

    fun start() {
        if (!available()) return
        if (!started.compareAndSet(false, true)) {
            refresh.value++
            return
        }
        scope.launch {
            // Both completion-before-save and process recreation can start with READY.
            combine(
                localModelRepository.observeAll(),
                settingRepository.observePlatformV2s().onStart { emit(emptyList()) },
                refresh
            ) { models, _, _ ->
                models.filter { it.status == LocalModelStatus.READY }.mapTo(mutableSetOf()) { it.catalogEntryId }
            }.collect { ready ->
                if (ready.isNotEmpty()) onModelsBecameReady(ready)
            }
        }
    }

    suspend fun onModelsBecameReady(catalogEntryIds: Set<String>) {
        if (!available()) return
        lock.withLock {
            settingRepository.fetchPlatformV2s()
                .filter { platform ->
                    !platform.enabled &&
                        platform.compatibleType == ClientType.LITERT_LM &&
                        platform.model in catalogEntryIds &&
                        requested(platform)
                }
                .forEach { platform ->
                    if (available() && requested(platform)) settingRepository.updatePlatformV2(platform.copy(enabled = true))
                }
        }
    }
}
