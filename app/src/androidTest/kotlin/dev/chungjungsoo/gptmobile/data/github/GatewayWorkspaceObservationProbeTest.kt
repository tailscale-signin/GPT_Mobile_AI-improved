package dev.chungjungsoo.gptmobile.data.github

import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.chungjungsoo.gptmobile.BuildConfig
import dev.chungjungsoo.gptmobile.presentation.StartupDependencies
import dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in observer of an already accepted task; no fixture, admission, live read or graph write. */
@RunWith(AndroidJUnit4::class)
class GatewayWorkspaceObservationProbeTest {
    @Test fun observeSelectedRetainedGraph() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        // Ordinary discovery reports a skip, never a passing qualification or an empty receipt.
        assumeTrue("NOT_QUALIFIED: select an accepted task with the restart qualifier", arguments.containsKey("gatewayGraphProbe"))
        check(arguments.getString("gatewayGraphProbe") == "observe") { "GRAPH_PROBE_MODE_INVALID" }
        val command = arguments.getString("gatewayGraphCommand").orEmpty()
        val chat = arguments.getString("gatewayGraphRoom")?.toIntOrNull()
        val nonce = arguments.getString("gatewayGraphNonce").orEmpty()
        val challenge = arguments.getString("gatewayGraphChallenge").orEmpty()
        val source = arguments.getString("gatewayGraphSource").orEmpty()
        check(command.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) && chat != null && chat > 0) { "GRAPH_PROBE_SELECTION_INVALID" }
        check(nonce.matches(GatewayWorkspaceObservation.SHA256) && challenge.matches(GatewayWorkspaceObservation.SHA256)) { "GRAPH_PROBE_CHALLENGE_INVALID" }
        check(source.matches(Regex("[a-f0-9]{40}")) && BuildConfig.APP_COMMIT == source) { "GRAPH_PROBE_SOURCE_MISMATCH" }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext.applicationContext
        val probePackage = instrumentation.context.packageName
        check(context.packageName == BuildConfig.APPLICATION_ID && probePackage == context.packageName + ".test") { "GRAPH_PROBE_PACKAGE_MISMATCH" }
        check(context.packageManager.checkSignatures(context.packageName, probePackage) == PackageManager.SIGNATURE_MATCH) { "GRAPH_PROBE_SIGNATURE_MISMATCH" }

        val observation = try {
            withTimeout(20_000L) {
                StartupRecoveryGate.awaitReady()
                val repository = EntryPointAccessors.fromApplication(context, StartupDependencies::class.java).gatewayEngineeringRepository()
                fun identity(binding: GatewayEngineeringBinding) = buildJsonObject {
                    put("request", Json.encodeToJsonElement(binding.request))
                    put("profile_uid", binding.profileUid)
                    put("endpoint", binding.endpoint)
                    put("gateway_id", binding.gatewayId)
                    put("principal_id", binding.principalId)
                    put("job_id", binding.job?.id)
                    binding.originalContext?.let { put("original_context", Json.encodeToJsonElement(it)) }
                    binding.executionAdmission?.binding?.let { put("execution_binding_sha256", GatewayWorkspaceObservation.digest(it)) }
                    put("local_run_id", binding.localRunId)
                    put("local_user_message_id", binding.localUserMessageId)
                    put("local_assistant_message_id", binding.localAssistantMessageId)
                }
                suspend fun selected() = repository.bindingHeaders(chat).singleOrNull { it.request.requestId == command }
                    ?: error("GRAPH_PROBE_BINDING_UNAVAILABLE")
                val before = selected()
                val board = try {
                    repository.savedWorkspace(command)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Do not send exception text, private source or credential details through instrumentation.
                    null
                } ?: error("GRAPH_PROBE_SAVED_GRAPH_UNAVAILABLE")
                val after = selected()
                check(identity(before) == identity(after)) { "GRAPH_PROBE_OWNER_CHANGED" }
                val job = requireNotNull(after.job) { "GRAPH_PROBE_JOB_UNAVAILABLE" }
                val history = requireNotNull(board.historicalObservation) { "GRAPH_PROBE_NOT_HISTORICAL" }
                val nodes = (board.taskPlan["items"] as? JsonArray)?.map { it as? JsonObject ?: error("GRAPH_PROBE_NODE_INVALID") }
                    ?: error("GRAPH_PROBE_NODES_UNAVAILABLE")
                check(board.state == "HISTORICAL" && board.jobId == job.id && board.gatewayId == after.gatewayId && board.principalId == after.principalId) { "GRAPH_PROBE_OWNER_MISMATCH" }
                check(history.graphComplete && history.taskCount > 0 && nodes.size == history.taskCount && history.shownTasks == nodes.size && board.requirements.isNotEmpty()) { "GRAPH_PROBE_GRAPH_INCOMPLETE" }
                check(board.availableActions.isEmpty() && board.workers.isEmpty() && board.commands.isEmpty() && board.acceptanceProgress.isEmpty() && board.ciProgress.isEmpty()) { "GRAPH_PROBE_AUTHORITY_RESTORED" }
                check(
                    board.taskPlan["completion_authority"] == JsonPrimitive(false) &&
                        nodes.all {
                            it["state"] == JsonPrimitive("HISTORICAL_UNVERIFIED") && it["ready"] == JsonPrimitive(false) && it["receipt_ids"] == JsonArray(emptyList())
                        } &&
                        board.requirements.all { it["state"] == JsonPrimitive("HISTORICAL_UNVERIFIED") }
                ) { "GRAPH_PROBE_AUTHORITY_RESTORED" }
                val graph = buildJsonObject {
                    put("head_sha", board.headSha)
                    put("revision", board.revision)
                    board.taskPlan["head_sha"]?.let { put("plan_head_sha", it) }
                    board.taskPlan["plan_revision"]?.let { put("plan_revision", it) }
                    put("task_count", history.taskCount)
                    put(
                        "requirements",
                        JsonArray(
                            board.requirements.map { row ->
                                JsonObject(row.filterKeys { it in setOf("id", "type", "phase", "depends_on", "definition_sha256") })
                            }
                        )
                    )
                    put(
                        "nodes",
                        JsonArray(
                            nodes.map { row ->
                                JsonObject(row.filterKeys { it in setOf("id", "role", "depends_on", "requirement_ids", "definition_sha256", "omitted_paths") })
                            }
                        )
                    )
                }
                fun privateDigest(value: JsonObject) = GatewayWorkspaceObservation.digest(nonce + "\n" + GatewayWorkspaceObservation.digest(value))
                val selection = listOf(nonce, command, job.id, job.conversationId.orEmpty(), after.gatewayId.orEmpty(), after.principalId.orEmpty(), chat.toString(), after.request.model)
                buildJsonObject {
                    put("schema", "gateway.android.saved-graph-observation.v1")
                    put("challenge", challenge)
                    put("source_revision", BuildConfig.APP_COMMIT)
                    put("target_package", context.packageName)
                    put("probe_package", probePackage)
                    put("signature_match", true)
                    put("pid", Process.myPid())
                    put("selection_sha256", GatewayWorkspaceObservation.digest(JsonArray(selection.map(::JsonPrimitive)).toString()))
                    put("owner_sha256", privateDigest(identity(after)))
                    put("graph_sha256", privateDigest(graph))
                    put("observed_at_ms", history.observedAtMillis)
                    put("stored_revision", board.revision)
                    put("requirement_count", board.requirements.size)
                    put("task_count", nodes.size)
                    put("graph_complete", true)
                    put("details_complete", history.detailsComplete)
                    put("source_matches_saved_job", history.sourceMatchesSavedJob)
                    put("revision_matches_saved_job", history.revisionMatchesSavedJob)
                    put("authority_cleared", true)
                }
            }
        } catch (_: Exception) {
            // Storage/credential failures can contain private serialized values. Export no cause.
            throw AssertionError("GRAPH_PROBE_SAVED_GRAPH_UNAVAILABLE")
        }
        instrumentation.sendStatus(2, Bundle().apply { putString("gateway_workspace_graph_observation", observation.toString()) })
    }
}
