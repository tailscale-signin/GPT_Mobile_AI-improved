package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/** One encrypted historical graph per saved job. Ordinary binding/event reads never hydrate it. */
@Singleton
class GatewayWorkspaceObservationStore @Inject constructor(
    private val workspace: WorkspaceRepository,
    private val jobs: GatewayJobRepository,
    private val engineering: GatewayEngineeringStore,
    private val settings: SettingRepository
) {
    private val journal = GatewayWorkspaceObservationJournal(
        load = workspace::protectedSynthesisCheckpoint,
        save = { owner, reference, payload ->
            workspace.saveProtectedSynthesisCheckpoint(reference, owner.chatId, owner.jobId, payload)
        }
    )

    /** Capture before live identity verification so a changed credential record cannot adopt its response. */
    internal suspend fun prepare(binding: GatewayEngineeringBinding): GatewayWorkspaceObservationOwner? = safely {
        if (!engineering.permitsOutputRetention(binding.chatId)) return@safely null
        val retained = engineering.bindingHeader(binding.request.requestId) ?: return@safely null
        if (retained.request != binding.request ||
            retained.chatId != binding.chatId ||
            retained.profileUid != binding.profileUid ||
            retained.endpoint != binding.endpoint ||
            retained.gatewayId != binding.gatewayId ||
            retained.principalId != binding.principalId ||
            retained.job?.id != binding.job?.id ||
            retained.job?.headSha != binding.job?.headSha ||
            retained.job?.revision != binding.job?.revision ||
            retained.job?.branch != binding.job?.branch ||
            retained.job?.acceptance != binding.job?.acceptance ||
            retained.originalContext != binding.originalContext ||
            retained.executionAdmission != binding.executionAdmission ||
            retained.localRunId != binding.localRunId ||
            retained.localUserMessageId != binding.localUserMessageId ||
            retained.localAssistantMessageId != binding.localAssistantMessageId
        ) {
            return@safely null
        }
        val job = binding.job ?: return@safely null
        val gateway = binding.gatewayId?.takeIf(String::isNotBlank) ?: return@safely null
        val principal = binding.principalId?.takeIf(String::isNotBlank) ?: return@safely null
        if (job.gatewayId != gateway ||
            job.principalId != principal ||
            job.commandId != binding.request.requestId ||
            job.repository != binding.request.repository ||
            !job.headSha.orEmpty().isWorkspaceSha()
        ) {
            return@safely null
        }
        val route = jobs.originalRoute(binding.profileUid, binding.endpoint)
        val configuration = route.configurationRevision ?: return@safely null
        val features = settings.getFeatureSettings()
        binding.originalContext?.let { original ->
            val selected = features.conversationGitHub[binding.chatId] ?: return@safely null
            if (original.connectionUid != selected.connectionUid ||
                original.owner != selected.owner ||
                original.repo != selected.repo ||
                original.ref != selected.ref ||
                original.mainProfileUid != selected.mainProfileUid
            ) {
                return@safely null
            }
        }
        val accepted = job.acceptance.takeIf { it.isNotEmpty() } ?: binding.request.acceptance
        val definitions = accepted.map { requirement ->
            buildJsonObject {
                put("id", requirement.id)
                put("type", requirement.type)
                put("phase", requirement.phase)
                put("paths", JsonArray(requirement.paths.map(::JsonPrimitive)))
                put("checks", JsonArray(requirement.checks.map(::JsonPrimitive)))
                put("depends_on", JsonArray(requirement.dependsOn.map(::JsonPrimitive)))
                put(
                    "evidence",
                    JsonArray(
                        requirement.evidence.map { item ->
                            buildJsonObject {
                                put("kind", item.kind)
                                put("name", item.name)
                            }
                        }
                    )
                )
            }
        }
        val request = binding.request
        val requestIdentity = buildJsonObject {
            put("request", Json.encodeToJsonElement(request))
            binding.originalContext?.let { put("original_context", Json.encodeToJsonElement(it)) }
            binding.executionAdmission?.binding?.let { put("execution_binding_sha256", GatewayWorkspaceObservation.digest(it)) }
            put("local_run_id", binding.localRunId)
            put("local_user_message_id", binding.localUserMessageId)
            put("local_assistant_message_id", binding.localAssistantMessageId)
        }
        GatewayWorkspaceObservationOwner(
            binding.chatId, request.requestId, binding.profileUid, binding.endpoint, gateway, principal,
            job.id, request.repository, job.branch, GatewayWorkspaceObservation.digest(requestIdentity), configuration,
            definitions, request.objective
        )
    }

    internal suspend fun retain(binding: GatewayEngineeringBinding, expected: GatewayWorkspaceObservationOwner?, board: GatewayAgentWorkspace): Boolean = safely {
        if (expected == null || prepare(binding) != expected) return@safely false
        board.requireBinding(binding)
        journal.retain(expected, board) && prepare(binding) == expected
    } ?: false

    internal suspend fun read(binding: GatewayEngineeringBinding): GatewayAgentWorkspace? = safely {
        val owner = prepare(binding) ?: return@safely null
        val job = binding.job ?: return@safely null
        val restored = journal.read(owner, job.headSha, job.revision) ?: return@safely null
        restored.takeIf { prepare(binding) == owner }
    }

    private suspend fun <T> safely(block: suspend () -> T?): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
