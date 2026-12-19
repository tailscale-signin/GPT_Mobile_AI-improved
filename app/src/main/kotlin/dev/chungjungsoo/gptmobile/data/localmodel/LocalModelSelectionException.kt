package dev.chungjungsoo.gptmobile.data.localmodel

/** Closed selection failures retain actionable guidance without exposing model paths. */
internal class LocalModelSelectionException(val reason: Reason) : IllegalStateException(reason.guidance) {
    enum class Reason(val guidance: String) {
        MISSING_DOWNLOAD("This local model is not downloaded. Download it from Settings → Local Models, then retry."),
        INCOMPATIBLE_ACCELERATOR("This download is an NPU package. Download its GPU / CPU edition in Local Models, or select NPU in this profile.")
    }
}
