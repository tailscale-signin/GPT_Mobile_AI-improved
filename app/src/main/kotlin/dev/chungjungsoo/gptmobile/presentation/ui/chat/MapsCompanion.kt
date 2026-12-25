package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import dev.melo.gptmobile.plugin.MapPreviewRequest
import dev.melo.gptmobile.plugin.PluginProtocol

internal object MapsCompanion {
    data class Endpoint(val component: ComponentName, val version: String)

    fun endpoint(context: Context): Endpoint? {
        val manager = context.packageManager
        val component = ComponentName(PluginProtocol.MAPS_PACKAGE, PluginProtocol.MAPS_ACTIVITY)
        if (manager.checkSignatures(context.packageName, component.packageName) != PackageManager.SIGNATURE_MATCH) return null
        return try {
            val activity = manager.getActivityInfo(component, PackageManager.GET_META_DATA)
            if (!activity.exported ||
                !activity.enabled ||
                !activity.applicationInfo.enabled ||
                activity.permission != PluginProtocol.MAPS_PERMISSION ||
                !PluginProtocol.acceptsProtocol(activity.metaData?.getInt(PluginProtocol.META_PROTOCOL) ?: 0)
            ) {
                return null
            }
            Endpoint(component, manager.getPackageInfo(component.packageName, 0).versionName.orEmpty())
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    fun open(context: Context, target: Endpoint, data: LocationMapData): Boolean {
        if (endpoint(context) != target) return false
        val origin = data.origin.takeIf { data.showOrigin && it.isValid }
            ?.let { MapPreviewRequest.Pin(it.latitude, it.longitude, data.title.take(MapPreviewRequest.MAX_LABEL)) }
        val places = data.places.asSequence().filter { it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 }
            .take(MapPreviewRequest.MAX_PLACES)
            .map { MapPreviewRequest.Pin(it.latitude, it.longitude, it.name.take(MapPreviewRequest.MAX_LABEL)) }
            .toList()
        if (origin == null && places.isEmpty()) return false
        val request = MapPreviewRequest(data.title.take(MapPreviewRequest.MAX_LABEL), origin, places)
        val intent = Intent().setComponent(target.component)
            .putExtra(PluginProtocol.META_PROTOCOL, PluginProtocol.VERSION)
            .putExtra(MapPreviewRequest.TITLE, request.title)
            .putExtra(MapPreviewRequest.SHOW_ORIGIN, request.origin != null)
            .putExtra(MapPreviewRequest.COORDINATES, request.coordinates())
            .putExtra(MapPreviewRequest.LABELS, request.labels())
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
