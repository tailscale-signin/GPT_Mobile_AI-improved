package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LocalMakeMesh
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshReview
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshStudio
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.studioSource
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioStage

@Composable
internal fun StudioEntry(home: Boolean) {
    val defaults = StudioPreferences.observe()
    if (!defaults.isLoaded) return
    val mesh = hiltViewModel<MeshSession>(key = "mesh-entry-$home")
    LaunchedEffect(mesh) { mesh.bind(false) }
    LaunchedEffect(mesh, defaults) { mesh.applyDefaults(defaults) }
    val models by mesh.records.collectAsStateWithLifecycle()
    fun openStudio() {
        if (defaults.meshEnabled) mesh.review(null, MeshReview.STUDIO) else mesh.show()
    }
    if (home && (defaults.meshEnabled || models.isNotEmpty())) {
        IconButton(onClick = ::openStudio, modifier = Modifier.testTag("mesh.open")) {
            Icon(Icons.Rounded.ViewInAr, if (defaults.meshEnabled) "3D Studio" else "Saved models", tint = MaterialTheme.colorScheme.primary)
        }
    } else if (!home && defaults.meshEnabled) {
        OutlinedButton(onClick = ::openStudio, modifier = Modifier.fillMaxWidth()) { Text("Open 3D Studio") }
    }
    val session = hiltViewModel<StudioSession>(key = if (home) "studio-home" else "studio-market")
    val jobs by session.jobs.collectAsStateWithLifecycle()
    if (session.sheet != null || mesh.draft != null) {
        LaunchedEffect(session) { session.bind(false) }
    }
    val tripo = rememberTripoImages(session, mesh, jobs, defaults.meshEnabled && (session.sheet != null || mesh.draft != null))
    val concept: ((String) -> Unit)? = if (defaults.imageEnabled) {
        { description ->
            session.show(StudioLaunch(prompt = description, operation = StudioOperation.CREATE))
        }
    } else {
        null
    }
    MeshStudio(mesh, studioImages = tripo?.images.orEmpty(), onConcept = concept)
    if (home && defaults.imageEnabled) {
        IconButton(onClick = { session.show(StudioLaunch(library = true)) }, modifier = Modifier.testTag("images.home")) {
            Icon(Icons.Rounded.PhotoLibrary, "Images", tint = MaterialTheme.colorScheme.primary)
        }
    } else if (defaults.imageEnabled) {
        OutlinedButton(onClick = { session.show(StudioLaunch()) }, modifier = Modifier.fillMaxWidth().testTag("images.market")) {
            Icon(Icons.Rounded.PhotoLibrary, null)
            Text("Open Image Studio", Modifier.padding(start = 8.dp))
        }
    }
    if (session.sheet != null) {
        val launch: (String) -> Unit = { path ->
            session.dismiss()
            mesh.showReference(path)
        }
        val context = LocalContext.current
        val convert = ImageMeshAction(
            !mesh.busy && !session.submitting,
            mesh.preparingImage,
            if (mesh.connectingImage) mesh::cancelImageConnection else null
        ) { image ->
            if (!mesh.busy && !session.submitting && session.publicLibrary) {
                session.dismiss()
                mesh.convertImage(
                    image,
                    mesh.composerOptions,
                    { image.studioSource(session.jobs.value).takeIf { session.publicLibrary } },
                    owner = null,
                    accepted = {},
                    failed = { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
                )
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(
            LocalMakeMesh provides launch.takeIf { defaults.meshEnabled },
            LocalImageMeshAction provides convert,
            LocalTripoImages provides tripo
        ) {
            StudioHost(session, jobs)
        }
    }
}

@Composable
internal fun StudioHost(
    session: StudioSession,
    jobs: List<StudioJob>,
    privateMode: Boolean = false,
    afterTurn: Int = 0,
    owner: (suspend () -> ChatRoomV2)? = null,
    onAttach: ((String) -> Unit)? = null,
    onText: ((String) -> Unit)? = null,
    accepted: (StudioLaunch, StudioJob) -> Unit = { _, _ -> }
) {
    val launch = session.sheet ?: return
    val defaults = StudioPreferences.observe()
    if (!defaults.isLoaded) return
    if (!defaults.imageEnabled && !launch.library) {
        LaunchedEffect(session, session.submitting) { session.dismiss() }
        return
    }
    val images = remember(jobs) { jobs.flatMap { it.images } }
    val context = LocalContext.current
    val permission = "android.permission.ACCESS_LOCAL_NETWORK"
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) session.load(StudioRoute.GATEWAY) else session.error = "Allow local network access to use Windows Gateway."
    }
    val needsGrant = Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
    key(launch, session.selectedJob) {
        StudioDialog(
            onDismiss = session::dismiss,
            images = images,
            models = session.models,
            loading = session.fetching || session.submitting,
            error = session.error,
            onLoad = { route ->
                if (!privateMode && route == StudioRoute.GATEWAY && needsGrant) ask.launch(permission) else session.load(route)
            },
            onAutoLoad = { session.load(if (needsGrant || privateMode) StudioRoute.DEVICE else null) },
            onSubmit = { session.submit(it, afterTurn, owner, accepted) },
            onUpdate = session::update,
            onDelete = { session.delete(it.jobId, it.id) },
            startInLibrary = launch.library,
            initialForm = launch.initialForm ?: defaults.image.let { form ->
                val original = images.firstOrNull { !launch.library && it.id == launch.imageId }
                val draft = original?.let { form.forImage(it, launch.operation.takeUnless { it == StudioOperation.CREATE } ?: StudioOperation.EDIT) }
                    ?: form.copy(operation = launch.operation, references = launch.references)
                if (privateMode && draft.route != StudioRoute.DEVICE) draft.changeModel(StudioRoute.DEVICE) else draft
            }.copy(prompt = launch.prompt),
            session = session,
            reviewFirst = launch.reviewFirst || launch.composer && launch.initialForm?.prompt?.isNotBlank() == true,
            initialPrompt = launch.prompt,
            initialImageId = launch.imageId,
            initialReferences = launch.references,
            initialQuality = launch.quality,
            initialOperation = launch.operation,
            privateMode = privateMode,
            onUseInChat = onAttach?.let { attach -> { file -> session.attach(file, attach) } },
            onSendAsText = if (launch.composer && onText != null) {
                { text ->
                    session.dismiss()
                    onText(text)
                }
            } else {
                null
            },
            jobsContent = {
                if (!privateMode && jobs.isNotEmpty()) StudioUsage(jobs.map { it.id + it.images.size }, mesh = false)
                val recent = jobs.filter { it.active || it.images.isEmpty() }
                if (recent.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                        recent.forEach { job ->
                            key(job.id) {
                                if (job.stage == StudioStage.DAMAGED && !privateMode) {
                                    DamagedStudioItem(job.id, { session.exportDamaged(job.id, it) }) { session.delete(job.id) }
                                } else {
                                    StudioCard(job, session, compact = true, privateMode = privateMode)
                                }
                            }
                        }
                    }
                }
            }
        )
    }
}

@Composable
internal fun StudioCard(
    job: StudioJob,
    session: StudioSession,
    compact: Boolean = false,
    onEditPrompt: ((StudioRequest) -> Unit)? = null,
    privateMode: Boolean = false,
    inlineModels: InlineImageModels? = null
) {
    StudioResult(
        job = job,
        inlineModels = inlineModels,
        compact = compact,
        privateMode = privateMode,
        versions = { image -> session.jobs.value.flatMap { it.images }.versionsOf(image) },
        onStop = { session.stop(job.id) },
        onResume = { session.resume(job.id) },
        onDismiss = { session.delete(job.id) },
        onEditPrompt = onEditPrompt ?: { request ->
            session.show(StudioLaunch(initialForm = request.retryForm()))
        },
        onOpen = { image -> session.show(StudioLaunch(library = true, imageId = image.id)) },
        onUpdate = session::update,
        onDraft = { form -> session.show(StudioLaunch(initialForm = form, reviewFirst = true)) }
    )
}
