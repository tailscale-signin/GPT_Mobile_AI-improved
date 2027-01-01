package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ComposerOverlayAnchor
import dev.chungjungsoo.gptmobile.studio.StudioRoute

private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

@Composable
internal fun StudioQuickPopup(
    anchor: ComposerOverlayAnchor,
    expanded: Boolean,
    form: StudioForm,
    session: StudioSession,
    privateMode: Boolean,
    onChange: (StudioForm) -> Unit,
    onDismiss: () -> Unit,
    onLoad: ((StudioRoute?) -> Unit)? = null
) {
    var page by remember(session, privateMode) { mutableStateOf(QuickPage.MAIN) }
    StudioPopupWindow(
        anchor = anchor,
        expanded = expanded,
        privateMode = privateMode,
        tagPrefix = "studio.quick",
        title = "Image settings",
        onDismiss = onDismiss,
        onBack = if (page == QuickPage.MAIN) null else ({ page = QuickPage.MAIN })
    ) { close ->
        val context = LocalContext.current
        val owner = remember(session, expanded) { session.sheet }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (expanded && !privateMode && session.sheet === owner) {
                if (granted) session.load(StudioRoute.GATEWAY) else session.error = "Allow local network access to use Windows Gateway."
            }
        }
        fun load(route: StudioRoute?) {
            val restricted = Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(LOCAL_NETWORK_PERMISSION) != PackageManager.PERMISSION_GRANTED
            when {
                !expanded -> Unit
                onLoad != null -> onLoad(if (privateMode) StudioRoute.DEVICE else route)
                privateMode || (restricted && route == null) -> session.load(StudioRoute.DEVICE)
                restricted && route == StudioRoute.GATEWAY -> ask.launch(LOCAL_NETWORK_PERMISSION)
                else -> session.load(route, form.key.takeIf { form.route == route })
            }
        }
        LaunchedEffect(expanded, privateMode) {
            if (expanded) {
                page = QuickPage.MAIN
                if (onLoad == null) load(form.route)
            }
        }
        val history by session.jobs.collectAsState()
        StudioQuickPanel(
            form = form,
            privateMode = privateMode,
            models = session.models,
            loading = session.fetching,
            error = session.error,
            page = page,
            onPage = { page = it },
            onLoad = ::load,
            onChange = { if (expanded) onChange(it) },
            onDismiss = close,
            onLookup = if (privateMode || onLoad != null) null else ({ id -> if (expanded) session.lookupImageModel(id) }),
            history = if (privateMode || !session.publicLibrary) emptyList() else history,
            onDiscoverCloud = if (privateMode || onLoad != null) null else ({ if (expanded) session.discoverCloudModels(form.key) })
        )
    }
}
