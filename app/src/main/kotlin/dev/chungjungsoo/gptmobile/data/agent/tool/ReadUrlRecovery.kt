package dev.chungjungsoo.gptmobile.data.agent.tool

/** Document identity applies to a particular response. It says nothing about sibling pages. */
internal object ReadUrlRecovery {
    private val freshPlaceholders = setOf("0".repeat(64), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")

    enum class Refusal(val code: String, val guidance: String) {
        DOCUMENT_REPLACED(
            "SOURCE_CHANGED",
            "This address returned a web page instead of the expected document. Keep the earlier excerpt. Use its exact nextReadArguments or choose a separate source."
        ),
        PDF_RANGE_ON_OTHER_SOURCE(
            "INVALID_ARGUMENTS",
            "This source has no PDF pages. For a fresh web read, keep the URL and domain rules and omit the document options. Never remove a document identity to continue an excerpt."
        )
    }

    fun documentRefusal(
        extension: String?,
        extract: Boolean,
        page: Int,
        limit: Int,
        offset: Int,
        digest: String?
    ): Refusal? = when {
        // Some providers fill optional schema fields with zeroes or the SHA-256 of no bytes.
        // Only a fresh text read can ignore them. Actual document bytes always use the supplied pin.
        extension == null && !extract && page == 1 && offset == 0 && digest in freshPlaceholders -> null
        extension == null && (digest != null || offset > 0) -> Refusal.DOCUMENT_REPLACED
        extension == "pdf" -> null
        // A model may populate a PDF page limit for every web read. It is inert on an
        // ordinary initial HTML/text request. Never reinterpret a continuation or a range.
        extension == null && !extract && page == 1 -> null
        page != 1 || limit != 100 -> Refusal.PDF_RANGE_ON_OTHER_SOURCE
        else -> null
    }

    /** Only the host circuit uses this distinction. Exact-operation and total budgets always apply. */
    fun pageFailure(scope: String, code: String?): Boolean =
        "|host=" in scope &&
            when (code) {
                "READER_FAILED", "SOURCE_CHANGED", "INVALID_ARGUMENTS", "SOURCE_UNAVAILABLE", "SOURCE_PAYMENT_REQUIRED" -> true
                else -> false
            }
}
