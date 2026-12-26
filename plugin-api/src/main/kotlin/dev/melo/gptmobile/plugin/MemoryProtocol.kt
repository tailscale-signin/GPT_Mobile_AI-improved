package dev.melo.gptmobile.plugin

/** Changing the encoder changes cache and index compatibility, even at equal dimensions. */
object MemoryProtocol {
    const val MODEL = "89ad3c74175dd8caa398cc22b657296d94302d20c525c12b58b29420f7249749"
    const val MAX_CHARS = 4000
    const val DIMENSIONS = 100

    fun validated(model: String?, vector: FloatArray?): FloatArray {
        require(model == MODEL && vector != null && vector.size == DIMENSIONS && vector.all(Float::isFinite)) {
            "Incompatible offline memory response"
        }
        return vector
    }
}
