package dev.chungjungsoo.gptmobile.data.model

/** Display metadata never changes a saved feature, plugin or tool identity. */
enum class FeatureMaturity {
    STABLE,
    BETA;

    fun displayTitle(title: String): String = if (this == BETA) "$title (BETA)" else title
}
