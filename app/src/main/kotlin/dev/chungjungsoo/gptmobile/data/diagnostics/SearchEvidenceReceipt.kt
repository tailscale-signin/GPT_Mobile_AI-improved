package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.Serializable

/** Bounded passage-cluster observations. These counts do not verify claims. */
@Serializable
data class SearchClaimCoverage(
    val candidateClusters: Int,
    val clustersWithPage: Int,
    val clustersWithMultiplePublishers: Int,
    val potentiallyConflictingClusters: Int
)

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
    val factualVerification: String = "NOT_ESTABLISHED_BY_ACQUISITION",
    val claimCoverage: SearchClaimCoverage? = null
)
