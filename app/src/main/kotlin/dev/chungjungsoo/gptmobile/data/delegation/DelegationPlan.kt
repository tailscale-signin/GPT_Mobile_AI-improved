package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A durable pointer to canonical evidence. It contains no source body or execution authority. */
@Serializable
data class SharedEvidenceReference(
    val id: String,
    val domain: String,
    val sourceId: String,
    val sourceVersion: String,
    val locator: String,
    val contentSha256: String,
    val scopeSha256: String,
    val observedAtMillis: Long
) {
    fun validate() {
        require(id.matches(DIGEST) && domain.matches(DOMAIN))
        require(sourceId.isNotBlank() && sourceId.length <= 160 && sourceId.none(Char::isISOControl))
        require(sourceVersion.isNotBlank() && sourceVersion.length <= 700 && sourceVersion.none(Char::isISOControl))
        require(locator.isNotBlank() && locator.length <= 320 && locator.none(Char::isISOControl))
        require(contentSha256.matches(DIGEST) && scopeSha256.matches(DIGEST) && observedAtMillis > 0)
        require(id == identity(domain, sourceId, sourceVersion, locator, contentSha256, scopeSha256, observedAtMillis))
    }

    companion object {
        private val DIGEST = Regex("[a-f0-9]{64}")
        private val DOMAIN = Regex("[a-z][a-z0-9_.-]{0,31}")

        private fun identity(domain: String, sourceId: String, sourceVersion: String, locator: String, contentSha256: String, scopeSha256: String, observedAtMillis: Long): String =
            researchHash(listOf(domain, sourceId, sourceVersion, locator, contentSha256, scopeSha256, observedAtMillis).joinToString("\n"))

        fun create(domain: String, sourceId: String, sourceVersion: String, locator: String, content: String, scopeSha256: String, observedAtMillis: Long): SharedEvidenceReference {
            require(domain.matches(DOMAIN) && scopeSha256.matches(DIGEST))
            val contentSha256 = researchHash(content)
            val reference = SharedEvidenceReference(
                id = identity(domain, sourceId, sourceVersion, locator, contentSha256, scopeSha256, observedAtMillis),
                domain = domain,
                sourceId = sourceId,
                sourceVersion = sourceVersion,
                locator = locator,
                contentSha256 = contentSha256,
                scopeSha256 = scopeSha256,
                observedAtMillis = observedAtMillis
            )
            reference.validate()
            return reference
        }
    }
}

/** Resolves references through their existing source owner and rechecks current authorization. */
internal object SharedEvidenceCatalog {
    data class CanonicalValue(val sourceVersion: String, val content: String)

    fun resolve(reference: SharedEvidenceReference, currentScopeSha256: String, nowMillis: Long, maxAgeMillis: Long, authorizedNow: Boolean, canonicalValue: CanonicalValue?): String? = runCatching {
        reference.validate()
        require(currentScopeSha256.matches(Regex("[a-f0-9]{64}")) && reference.scopeSha256 == currentScopeSha256)
        require(nowMillis >= reference.observedAtMillis && nowMillis - reference.observedAtMillis <= maxAgeMillis)
        require(authorizedNow)
        val current = requireNotNull(canonicalValue)
        require(current.sourceVersion == reference.sourceVersion)
        require(researchHash(current.content) == reference.contentSha256)
        current.content
    }.getOrNull()
}

@Serializable
data class DelegationPlanStep(
    val id: String,
    val role: DelegationTemplate.Role = DelegationTemplate.Role.RESEARCH,
    val instruction: String = "Gather supported findings and cite the supplied evidence.",
    val dependsOn: List<String> = emptyList(),
    val workerUid: String = "",
    val outputTokens: Int = 512,
    val contract: DelegationStepContract = DelegationStepContract()
)

/** Plans grant no tools or destinations. The existing admission policy remains authoritative. */
@Serializable
data class DelegationTaskPlan(val version: Int = 1, val steps: List<DelegationPlanStep> = emptyList(), val ultra: Boolean = false, val ultraReads: Boolean = false, val ultraPrimaryUid: String = "") {
    fun usesSelectedProfile(candidateUid: String, primaryUid: String): Boolean =
        ultra &&
            primaryUid.isNotBlank() &&
            ultraPrimaryUid == primaryUid &&
            candidateUid == primaryUid &&
            steps.any { it.workerUid == candidateUid }

    fun validate() {
        require(version == 1 && steps.size <= 12) { "Unsupported plan version or more than 12 steps" }
        require(steps.map { it.id }.distinct().size == steps.size) { "Duplicate step IDs" }
        require(ultra || !ultraReads && ultraPrimaryUid.isEmpty())
        if (ultra) {
            val roles = steps.map { it.id }
            val order = listOf("planner", "researcher", "crawler", "tools", "analyst", "code_review", "resolver", "critic")
            require(roles.lastOrNull() == "critic" && "analyst" in roles && roles == order.filter { it in roles }) { "Invalid ULTRA roles" }
            require(ultraPrimaryUid.isEmpty() || usesSelectedProfile(ultraPrimaryUid, ultraPrimaryUid))
            val external = steps.map { it.workerUid }.filter { it != ultraPrimaryUid }
            require(external.distinct().size == external.size)
            var paired = false
            steps.forEachIndexed { index, step ->
                require(step.workerUid.isNotBlank())
                val predecessors = roles.take(index)
                if (step.dependsOn != predecessors) {
                    // At most two independent specialists. The analyst and critic always wait.
                    require(!paired && predecessors.lastOrNull() in setOf("researcher", "crawler") && steps[index - 1].workerUid != step.workerUid)
                    require(step.id in setOf("crawler", "tools") && step.dependsOn == predecessors.dropLast(1))
                    paired = true
                }
                require(step.role == DelegationTemplate.Role.STRUCTURED_COMPARISON && step.contract.evidenceInputs.isEmpty())
            }
        }
        steps.forEach { step ->
            step.contract.validate()
            require(step.id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Invalid step ID" }
            require(step.instruction.isNotBlank() && step.instruction.length <= 1000 && step.outputTokens in 128..4096) { "Invalid step instruction or output budget" }
            require(step.dependsOn.distinct().size == step.dependsOn.size && step.dependsOn.all { parent -> parent != step.id && steps.any { it.id == parent } }) { "Missing or self dependency" }
        }
        ordered()
    }
    fun ordered(): List<DelegationPlanStep> {
        val result = mutableListOf<DelegationPlanStep>()
        val remaining = steps.toMutableList()
        while (remaining.isNotEmpty()) {
            val next = remaining.firstOrNull { step -> step.dependsOn.all { id -> result.any { it.id == id } } }
                ?: throw IllegalArgumentException("Plan dependency cycle")
            result += next
            remaining.remove(next)
        }
        return result
    }
    fun fingerprint(policy: String) = researchHash(Json.encodeToString(this) + "\n" + policy)
}

@Serializable
enum class PlanStepState { PENDING, RUNNING, COMPLETE, FAILED, INTERRUPTED, RECONCILIATION_REQUIRED, NOT_NEEDED }

internal fun DelegationStepCheckpoint.satisfied(): Boolean = status == PlanStepState.COMPLETE || id == "resolver" && status == PlanStepState.NOT_NEEDED

@Serializable
data class DelegationStepCheckpoint(
    val id: String,
    val status: PlanStepState = PlanStepState.PENDING,
    val attempts: Int = 0,
    val output: String = "",
    val evidenceIds: List<String> = emptyList(),
    val workerIdentity: String = "",
    val reason: String? = null,
    val evidenceReferences: List<SharedEvidenceReference> = emptyList(),
    val elapsedMillis: Long = 0
)

@Serializable
data class DelegationPlanCheckpoint(
    val version: Int = 1,
    val fingerprint: String,
    val steps: List<DelegationStepCheckpoint>,
    val reservedCalls: Int = 0,
    val deadlineEpochMs: Long = 0,
    val failedTokens: Long = 0,
    val canceledTokens: Long = 0
) {
    fun validate(plan: DelegationTaskPlan) {
        require(version == 1 && fingerprint.matches(Regex("[a-f0-9]{64}")) && reservedCalls in 0..48)
        require(failedTokens >= 0 && canceledTokens >= 0)
        require(steps.map { it.id } == plan.ordered().map { it.id })
        require(steps.all { it.attempts in 0..48 && it.elapsedMillis >= 0 && it.output.length <= 32768 && it.evidenceIds.size <= 2400 && it.evidenceReferences.size <= 64 })
        steps.flatMap { it.evidenceReferences }.forEach(SharedEvidenceReference::validate)
    }
    fun interrupted() = copy(steps = steps.map { if (it.status == PlanStepState.RUNNING) it.copy(status = PlanStepState.INTERRUPTED, reason = "PROCESS_INTERRUPTED") else it })
}
