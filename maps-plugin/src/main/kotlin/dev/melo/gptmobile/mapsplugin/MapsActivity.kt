package dev.melo.gptmobile.mapsplugin

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.TextView
import dev.melo.gptmobile.plugin.MapPreviewRequest
import dev.melo.gptmobile.plugin.PluginProtocol
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

class MapsActivity : Activity() {
    private var mapView: MapView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = runCatching {
            require(PluginProtocol.acceptsProtocol(intent.getIntExtra(PluginProtocol.META_PROTOCOL, 0)))
            MapPreviewRequest.decode(
                intent.getStringExtra(MapPreviewRequest.TITLE).orEmpty(),
                intent.getBooleanExtra(MapPreviewRequest.SHOW_ORIGIN, false),
                intent.getDoubleArrayExtra(MapPreviewRequest.COORDINATES) ?: doubleArrayOf(),
                intent.getStringArrayExtra(MapPreviewRequest.LABELS) ?: emptyArray()
            )
        }.getOrNull()
        if (request == null) {
            finish()
            return
        }

        val points = listOfNotNull(request.origin).plus(request.places)
        val headline = TextView(this).apply {
            val inset = (16 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
            gravity = Gravity.CENTER_VERTICAL
            text = request.title
            textSize = 18f
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            addView(headline)
        }

        MapLibre.getInstance(this)
        val view = MapView(this)
        mapView = view
        root.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        view.onCreate(savedInstanceState)
        view.addOnDidFailLoadingMapListener {
            headline.text = getString(R.string.map_unavailable, request.title)
        }
        view.getMapAsync { map ->
            val first = points.first()
            if (savedInstanceState == null) {
                map.cameraPosition = CameraPosition.Builder().target(LatLng(first.latitude, first.longitude)).zoom(14.0).build()
            }
            map.setStyle(Style.Builder().fromUri("https://tiles.openfreemap.org/styles/dark")) { style ->
                val markers = points.map { pin ->
                    Feature.fromGeometry(Point.fromLngLat(pin.longitude, pin.latitude)).apply {
                        addStringProperty("label", pin.label)
                    }
                }
                style.addSource(GeoJsonSource("preview-points", FeatureCollection.fromFeatures(markers)))
                style.addLayer(
                    CircleLayer("preview-markers", "preview-points").withProperties(
                        PropertyFactory.circleRadius(8f),
                        PropertyFactory.circleColor("#8DCAFF"),
                        PropertyFactory.circleStrokeColor("#172B44"),
                        PropertyFactory.circleStrokeWidth(3f)
                    )
                )
                map.addOnMapClickListener { coordinate ->
                    val feature = map.queryRenderedFeatures(map.projection.toScreenLocation(coordinate), "preview-markers").firstOrNull()
                    feature?.getStringProperty("label")?.let { headline.text = it }
                    feature != null
                }
                val bounds = points.map { LatLng(it.latitude, it.longitude) }.distinct()
                if (savedInstanceState == null && bounds.size > 1) {
                    map.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(bounds).build(), 96))
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        mapView?.onStart()
    }

    override fun onResume() {
        super.onResume()
        mapView?.onResume()
    }

    override fun onPause() {
        mapView?.onPause()
        super.onPause()
    }

    override fun onStop() {
        mapView?.onStop()
        super.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapView?.onLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView?.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        mapView?.onDestroy()
        mapView = null
        super.onDestroy()
    }
}
