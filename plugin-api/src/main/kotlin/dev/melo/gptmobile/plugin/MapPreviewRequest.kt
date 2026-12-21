package dev.melo.gptmobile.plugin

/** A bounded set of points passed to the Maps companion after the user opens a map. */
data class MapPreviewRequest(val title: String, val origin: Pin?, val places: List<Pin>) {
    data class Pin(val latitude: Double, val longitude: Double, val label: String) {
        internal val valid: Boolean
            get() = latitude in -90.0..90.0 && longitude in -180.0..180.0 && label.length <= MAX_LABEL
    }

    fun coordinates(): DoubleArray = listOfNotNull(origin).plus(places)
        .flatMap { listOf(it.latitude, it.longitude) }.toDoubleArray()

    fun labels(): Array<String> = listOfNotNull(origin).plus(places).map(Pin::label).toTypedArray()

    companion object {
        const val TITLE = "map_title"
        const val COORDINATES = "map_coordinates"
        const val LABELS = "map_labels"
        const val SHOW_ORIGIN = "map_show_origin"
        const val MAX_PLACES = 12
        const val MAX_LABEL = 120

        fun decode(title: String, hasOrigin: Boolean, coordinates: DoubleArray, labels: Array<String>): MapPreviewRequest? {
            if (title.length > MAX_LABEL ||
                labels.isEmpty() ||
                labels.size > MAX_PLACES + (if (hasOrigin) 1 else 0) ||
                coordinates.size != labels.size * 2
            ) {
                return null
            }
            val pins = labels.mapIndexed { index, label ->
                Pin(coordinates[index * 2], coordinates[index * 2 + 1], label).takeIf(Pin::valid) ?: return null
            }
            return if (hasOrigin) MapPreviewRequest(title, pins.first(), pins.drop(1)) else MapPreviewRequest(title, null, pins)
        }
    }
}
