package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.Serializable

/** Acquisition observations only. Neither a completed transport nor publisher diversity verifies a claim. */
@Serializable
data class SearchEvidenceReceipt(
    val evidenceStatus: String,
    val sourceCount: Int,
    val publisherCount: Int,
    val titleOnlySources: Int,
    val pageReadAttempts: Int,
    val pagesRead: Int,
    val requiredPageReads: Int,
    val verificationSearches: Int,
    val unresolvedReasons: List<String>,
    val completionReason: String,
    val factualVerification: String = "NOT_ESTABLISHED_BY_ACQUISITION"
)
