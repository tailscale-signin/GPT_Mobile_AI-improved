package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.studio.mesh.GLB_LIMIT
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshLibrary
import dev.chungjungsoo.gptmobile.studio.mesh.MeshManager
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.copyBounded
import dev.chungjungsoo.gptmobile.studio.mesh.inspectGlb
import dev.chungjungsoo.gptmobile.studio.mesh.meshError
import dev.chungjungsoo.gptmobile.studio.mesh.meshOps
import dev.chungjungsoo.gptmobile.studio.privateStudio
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class MeshDraft(
    val text: String = "",
    val photos: List<MeshInput> = emptyList(),
    val source: MeshRecord? = null,
    val operation: String = "generate",
    val options: MeshOptions = MeshOptions(),
    val composer: Boolean = false,
    val original: String = ""
)

@HiltViewModel
internal class MeshSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val manager: MeshManager
) : ViewModel() {
    private var watch: Job? = null
    private var task: Job? = null
    private var local: MeshLibrary? = null
    var privateMode by mutableStateOf(false)
        private set
    val records = MutableStateFlow<List<MeshRecord>>(emptyList())
    var afterTurn = 0
    var visible by mutableStateOf(false)
    var draft by mutableStateOf<MeshDraft?>(null)
    var detail by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
        private set
    var engines by mutableStateOf(emptyList<MeshEngine>())
    var engine by mutableStateOf<MeshEngine?>(null)
    var cloudEnabled by mutableStateOf(false)
        private set
    var testId by mutableStateOf<String?>(null)
        private set
    val store: MeshLibrary? get() = if (privateMode) local else manager.library

    private fun release() {
        val previous = local ?: return
        local = null
        CoroutineScope(Dispatchers.IO).launch { previous.clearPrivate() }
    }

    override fun onCleared() {
        release()
    }

    fun bind(protectedChat: Boolean) {
        if (watch != null && privateMode == protectedChat) return
        watch?.cancel()
        task?.cancel()
        busy = false
        dismiss()
        records.value = emptyList()
        release()
        privateMode = protectedChat
        watch = viewModelScope.launch {
            try {
                val library = if (protectedChat) {
                    withContext(Dispatchers.IO) { MeshLibrary.privateSession(context).also { it.load() } }.also { local = it }
                } else {
                    manager.open()
                    manager.library
                }
                library.records.collect { records.value = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = meshError(e)
            }
        }
    }

    fun show(form: MeshDraft? = null, id: String? = null) {
        if (busy) return
        visible = true
        cloudEnabled = false
        testId = null
        draft = form?.takeUnless { privateMode }
        detail = id
        engines = emptyList()
        engine = null
        error = null
    }

    fun dismiss() {
        if (busy) return
        visible = false
        cloudEnabled = false
        testId = null
        detail = null
        draft = null
        error = null
        engines = emptyList()
        engine = null
    }

    private fun action(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        task = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = meshError(e)
            } finally {
                if (currentCoroutineContext()[Job]?.isActive == true) busy = false
            }
        }
    }

    // Paid generation is opt-in for this form. Changing routes or closing it clears the flag.
    fun toggleCloud() {
        if (busy || privateMode) return
        if (!cloudEnabled) {
            cloudEnabled = true
            discover(true)
        } else {
            cloudEnabled = false
            engine = null
            engines = emptyList()
            error = null
        }
    }

    fun discover(cloud: Boolean, preferred: String? = null) = action {
        require(!privateMode && (!cloud || cloudEnabled))
        if (!cloud) cloudEnabled = false
        val prior = preferred ?: engine?.uid
        engines = emptyList()
        engine = null
        val found = manager.discover(cloud)
        engines = found
        engine = found.firstOrNull { it.uid == prior }
            ?: found.firstOrNull { draft?.operation in it.operations }
            ?: found.firstOrNull { "smoke" in it.operations }
            ?: found.firstOrNull()
    }

    fun testGateway() = action {
        val selected = requireNotNull(engine)
        require(!privateMode && !selected.cloud && "smoke" in selected.operations)
        val row = MeshRecord(title = "Local GPU test", operation = "smoke", engine = selected)
        manager.start(row, emptyList())
        testId = row.id
    }

    fun testComplete(id: String, uid: String) {
        if (id == testId && !busy && engine?.uid == uid && !cloudEnabled) {
            testId = null
            discover(false, uid)
        }
    }

    fun submit(owner: (suspend () -> ChatRoomV2)?, accepted: (MeshRecord, MeshDraft) -> Unit) = action {
        val form = requireNotNull(draft)
        val selected = requireNotNull(engine)
        require(!privateMode && (!selected.cloud || cloudEnabled) && form.operation != "smoke" && form.operation in selected.operations)
        val room = owner?.invoke()
        require(room?.privateStudio != true)
        val inputs = if (form.source != null) listOf(MeshInput()) else form.photos
        val row = MeshRecord(
            title = form.text.trim().ifEmpty { if (form.source == null) "Reference model" else "${meshOps[form.operation]} · ${form.source.title.take(70)}" },
            roomId = room?.id ?: 0, roomCreated = room?.createdAt ?: 0, afterTurn = afterTurn,
            engine = selected, options = form.options, operation = form.operation, parent = form.source?.id.orEmpty(),
            collection = form.source?.collection.orEmpty(), refs = inputs.size
        )
        manager.start(row, inputs)
        draft = null
        detail = row.id
        engine = null
        engines = emptyList()
        accepted(row, form)
    }

    fun importFile(uri: Uri, owner: (suspend () -> ChatRoomV2)?, accepted: (MeshRecord, MeshDraft) -> Unit) = action {
        val library = requireNotNull(store)
        val room = owner?.invoke()
        require(room?.privateStudio != true || library.ephemeral)
        val row = MeshRecord(roomId = room?.id ?: 0, roomCreated = room?.createdAt ?: 0, afterTurn = afterTurn, title = "Imported model", phase = "done", file = "model.glb", status = "Ready")
        withContext(Dispatchers.IO) {
            library.load()
            val file = library.artifact(row)
            check(requireNotNull(file.parentFile).mkdirs())
            try {
                requireNotNull(context.contentResolver.openInputStream(uri)).use { copyBounded(it, file, GLB_LIMIT.toLong()) }
                val info = inspectGlb(file)
                currentCoroutineContext().ensureActive()
                library.insert(row.copy(receipt = "Imported on device · ${info.triangles} triangles · ${info.materials} materials"))
            } catch (e: Exception) {
                file.delete()
                file.parentFile?.delete()
                throw e
            }
        }
        detail = row.id
        draft = null
        accepted(row, MeshDraft())
    }

    fun update(row: MeshRecord, name: String = row.title, group: String = row.collection, favourite: Boolean = row.favourite) = action {
        val library = requireNotNull(store)
        withContext(Dispatchers.IO) {
            library.change(row.id) { it.copy(title = name.trim().ifBlank { it.title }.take(180), collection = group.trim().take(48), favourite = favourite) }
        }
    }

    fun remove(row: MeshRecord) = action {
        require(!row.active)
        val library = requireNotNull(store)
        withContext(Dispatchers.IO) { library.remove(row.id) }
        detail = null
    }

    fun stop(row: MeshRecord) = action { manager.stop(row.id) }
    fun resume(row: MeshRecord) = action { manager.resume(row.id) }

    fun export(file: File, destination: Uri) = action {
        withContext(Dispatchers.IO) {
            file.inputStream().use { input ->
                requireNotNull(context.contentResolver.openOutputStream(destination, "wt")).use { output ->
                    check(input.copyTo(output) == file.length())
                }
            }
        }
    }
}
