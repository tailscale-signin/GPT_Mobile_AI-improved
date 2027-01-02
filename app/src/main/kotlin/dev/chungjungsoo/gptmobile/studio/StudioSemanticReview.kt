package dev.chungjungsoo.gptmobile.studio

/** Limited vocabulary of the installed DeepLab scene graph. A mention is not a required object:
 * prompts can negate objects, ask for text, describe styles or use figurative language. */
internal object StudioSemanticReview {
    private val categories = linkedMapOf(
        "airplane" to listOf("airplane", "airplanes", "aeroplane", "aeroplanes"),
        "bicycle" to listOf("bicycle", "bicycles"),
        "bird" to listOf("bird", "birds"),
        "boat" to listOf("boat", "boats"),
        "bottle" to listOf("bottle", "bottles"),
        "bus" to listOf("bus", "buses"),
        "car" to listOf("car", "cars"),
        "cat" to listOf("cat", "cats"),
        "chair" to listOf("chair", "chairs"),
        "cow" to listOf("cow", "cows"),
        "dining table" to listOf("dining table", "dining tables"),
        "dog" to listOf("dog", "dogs"),
        "horse" to listOf("horse", "horses"),
        "motorbike" to listOf("motorbike", "motorbikes", "motorcycle", "motorcycles"),
        "person" to listOf("person", "people", "man", "woman", "men", "women"),
        "potted plant" to listOf("potted plant", "potted plants"),
        "sheep" to listOf("sheep"),
        "sofa" to listOf("sofa", "sofas", "couch", "couches"),
        "train" to listOf("train", "trains"),
        "TV" to listOf("tv", "television", "televisions")
    )

    private val words = Regex("[\\p{L}\\p{N}]+")
    fun mentions(prompt: String): List<String> {
        val normalized = words.findAll(prompt.take(4000).lowercase(java.util.Locale.ROOT))
            .joinToString(" ") { it.value }
        val padded = " $normalized "
        return categories.filterValues { aliases -> aliases.any { padded.contains(" $it ") } }.keys.toList()
    }

    data class Observation(val detected: List<String>, val mentioned: List<String>) {
        val overlapping: List<String> get() = mentioned.filter { it in detected }
        val notDetected: List<String> get() = mentioned.filterNot { it in detected }
    }

    fun compare(prompt: String, detected: List<String>): Observation {
        val supported = detected.filter { it in categories }.distinct().take(5)
        return Observation(supported, mentions(prompt))
    }
}
