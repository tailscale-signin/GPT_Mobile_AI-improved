package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import android.os.Looper
import android.util.AtomicFile
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.validRouterMeshModelId
import dev.chungjungsoo.gptmobile.studio.mesh.validLocalMeshModelId
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

private fun validPickerIdentity(value: String): Boolean =
    value.length in 3..512 &&
        value.none(Char::isISOControl) &&
        StudioRoute.entries.any { value.startsWith("${it.name}/") }

/** Feature switches are independent of engine installation and of Tripo's separate opt-in. */
@Serializable
internal data class StudioDefaults(
    val imageEnabled: Boolean = true,
    val autoSendImages: Boolean = false,
    val meshEnabled: Boolean = true,
    val image: StudioForm = StudioForm(),
    val mesh: MeshOptions = MeshOptions(),
    val meshRoute: String = "GATEWAY",
    val meshProfileUid: String? = null,
    val freeProviders: Boolean = false,
    val freeOnly: Boolean = false,
    val followChatQuality: Boolean = false,
    val linkEnabled: Boolean = false,
    @Transient val isLoaded: Boolean = true,
    val meshModelId: String? = null,
    val imageFavourites: List<String> = emptyList(),
    val recentImageModels: List<String> = emptyList(),
    val autoRefreshImageCloud: Boolean = false
) {
    fun sanitized(): StudioDefaults {
        require(meshRoute in listOf("GATEWAY", "OPENROUTER", "TRIPO"))
        require(mesh.faces in 100..200000 && mesh.seed >= 0 && mesh.texture in listOf(512, 1024, 2048))
        require(mesh.frames in 8..48 && mesh.samples in 1..32 && mesh.device in listOf("auto", "gpu", "cpu"))
        require(meshProfileUid == null || meshProfileUid.isNotBlank() && meshProfileUid.length <= 256)
        require(meshModelId == null || if (meshRoute == "GATEWAY") validLocalMeshModelId(meshModelId) else validRouterMeshModelId(meshModelId))
        require(image.count in 1..4 && image.negative.length <= 2000 && image.style.length <= 160)
        require(image.key == null || image.key.length <= 2048 && image.key.startsWith("${image.route?.name}/"))
        return copy(
            // Strip one-shot input even if a caller hands us a draft or a restored retry.
            image = image.copy(
                operation = StudioOperation.CREATE,
                prompt = "",
                references = emptyList(),
                parent = null,
                mask = null,
                localCaption = "",
                requireSupportedOptions = true
            ),
            meshProfileUid = meshProfileUid.takeUnless { meshRoute == "TRIPO" },
            meshModelId = meshModelId.takeIf { meshRoute != "TRIPO" && meshProfileUid != null },
            imageFavourites = imageFavourites.filter(::validPickerIdentity).distinct().take(64),
            recentImageModels = recentImageModels.filter(::validPickerIdentity).distinct().take(32),
            isLoaded = true
        )
    }
}

internal object StudioPreferences {
    private val json = Json { ignoreUnknownKeys = true }
    private val pending = StudioDefaults(imageEnabled = false, meshEnabled = false, isLoaded = false)
    private val current = MutableStateFlow(pending)
    private val lock = Any()

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "studio-defaults-v1.json"))

    /** Background workers can resolve the first read. Never unblock an action from unloaded UI state. */
    fun read(context: Context): StudioDefaults {
        val snapshot = current.value
        if (snapshot.isLoaded || Looper.myLooper() == Looper.getMainLooper()) return snapshot
        return synchronized(lock) {
            if (!current.value.isLoaded) current.value = load(file(context))
            current.value
        }
    }

    internal fun load(file: AtomicFile): StudioDefaults = try {
        file.openRead().use {
            require(it.channel.size() <= 64 * 1024)
            json.decodeFromString<StudioDefaults>(it.readBytes().decodeToString()).sanitized()
        }
    } catch (_: FileNotFoundException) {
        StudioDefaults()
    } catch (_: Exception) {
        // A damaged settings record cannot grant access to either studio.
        StudioDefaults(imageEnabled = false, meshEnabled = false)
    }

    @Composable
    fun observe(): StudioDefaults {
        val context = LocalContext.current.applicationContext
        LaunchedEffect(context) {
            if (!current.value.isLoaded) withContext(Dispatchers.IO) { read(context) }
        }
        return current.collectAsState().value
    }

    /** Apply only the edited section to the latest snapshot, never a stale copy of the other studio. */
    suspend fun update(context: Context, transform: (StudioDefaults) -> StudioDefaults) = withContext(Dispatchers.IO + NonCancellable) {
        synchronized(lock) {
            val updated = transform(read(context)).sanitized()
            store(file(context), updated)
            current.value = updated
        }
    }

    internal fun store(file: AtomicFile, defaults: StudioDefaults) {
        val bytes = json.encodeToString(StudioDefaults.serializer(), defaults.sanitized()).encodeToByteArray()
        require(bytes.size <= 64 * 1024)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }
}
