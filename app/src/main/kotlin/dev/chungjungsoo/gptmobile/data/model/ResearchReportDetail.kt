package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class ResearchReportDetail(val label: String, val wordTarget: String, val studyLimit: Int, val packetTokens: Int, val requestedOutputTokens: Int) {
    BRIEF("Brief overview", "300–600", 6, 4000, 2048),
    DETAILED("Detailed research", "1200–1800", 16, 10000, 4096),
    COMPREHENSIVE("Comprehensive scientific report", "2000–3000", 28, 16000, 6144)
}
