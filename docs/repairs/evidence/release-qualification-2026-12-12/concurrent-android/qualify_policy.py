#!/usr/bin/env python3
"""Source-bound resumed-policy orchestration; persistence/Android remain excluded."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys

repo, jars, out = map(Path, sys.argv[1:4])
negative = len(sys.argv) == 5 and sys.argv[4] == "ignore_execution_gate"
out.mkdir(parents=True, exist_ok=True)
source = repo / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt"
raw = source.read_text()
start = raw.index("    /** Separate the resumed execution policy from the large evidence-preparation coroutine. */")
policy = raw[start:raw.index("    private fun gitHubRoundLimit", start)]
original_policy = policy
if negative:
    guard = "if (reuse && executionAllowed && !dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.reportOnly"
    assert policy.count(guard) == 1
    policy = policy.replace(guard, "if (reuse && !dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.reportOnly")
continuity_path = repo / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContinuity.kt"
continuity = continuity_path.read_text()
def member(start, end):
    offset = continuity.index(start)
    return continuity[offset:continuity.index(end, offset)].rstrip() + "\n"
members = [
    member("    private fun normalized(", "\n    private val workspaceHeader"),
    member("    private val workspaceHeader", "\n\n    /** Explicit separate analysis"),
    member("    fun request(", "\n\n    private fun headerRepository"),
    member("    private val reportFollowUps", "\n\n    // Limit this local route"),
    member("    fun reportOnly(", "\n    fun continuation("),
]
report_source = "package dev.chungjungsoo.gptmobile.data.github\ninternal object GitHubTaskContinuity {\n" + "\n".join(members) + "}\n"
steering_path = repo / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/queue/ConversationSteering.kt"
steering = steering_path.read_text()
context_path = repo / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubConversationContext.kt"
context = context_path.read_text()
context = context[context.index("data class GitHubConversationContext("):context.index(") {") + 1]
message_path = repo / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/entity/MessageV2.kt"
message = message_path.read_text()
for declaration in ("val id: Int", "val chatId: Int", "val createdAt: Long"):
    assert declaration in message
book_path = repo / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt"
decisions_path = repo / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChatDecisions.kt"

wrapper = """package dev.chungjungsoo.gptmobile.data.repository
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
class ChatRepositoryImpl(private val gitHubDecisions: GitHubChatDecisions?) {
""" + policy + """
    suspend fun restore(book: GitHubEvidenceBook, context: GitHubConversationContext?, user: MessageV2,
                        request: String, definitions: List<AgentToolDefinition>, reuse: Boolean,
                        allowed: Boolean, revision: String) =
        restoreGitHubTaskExecutionPolicy(book, context, user, request, definitions, reuse, allowed, revision)
}
"""
ports = """package dev.chungjungsoo.gptmobile.data.github
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Call(val name: String, val arguments: List<Any?> = emptyList())
data class GitHubChatDecision(val id: String)
class GitHubChatDecisions(private val calls: MutableList<Call>) {
    private val mutable = MutableStateFlow(listOf(GitHubChatDecision("before-load")))
    val decisions = mutable.asStateFlow()
    var onLoad: suspend () -> Unit = {}
    fun replace(value: List<GitHubChatDecision>) { mutable.value = value }
    suspend fun load() { calls += Call("load"); onLoad() }
}
class GitHubEvidenceBook(private val calls: MutableList<Call>, var failAt: String? = null) {
    private fun retain(name: String, vararg values: Any?) {
        calls += Call(name, values.toList())
        if (failAt == name) error("controlled " + name)
    }
    suspend fun retainDecisionWaits(decisions: List<GitHubChatDecision>, chatId: Int, context: GitHubConversationContext) =
        retain("waits", decisions, chatId, context)
    suspend fun authorizeTimeWindow(instruction: String, messageId: Int, messageCreatedSeconds: Long, executionAllowed: Boolean = true) =
        retain("time", instruction, messageId, messageCreatedSeconds, executionAllowed)
    suspend fun retainRemainingWork(instruction: String, instructionMessageId: Int, tools: List<AgentToolDefinition>, executionAllowed: Boolean = true) =
        retain("remaining", instruction, instructionMessageId, tools, executionAllowed)
    suspend fun admitGrantedExecution(requestMessageId: Int) = retain("admit", requestMessageId)
    suspend fun retainPolicy(revision: String, tools: List<AgentToolDefinition>) = retain("policy", revision, tools)
}
"""
test = """package dev.chungjungsoo.gptmobile.data.repository
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.github.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RestoredExecutionPolicyTest {
    private class Fixture(withStore: Boolean = true) {
        val calls = mutableListOf<Call>()
        val store = if (withStore) GitHubChatDecisions(calls) else null
        val book = GitHubEvidenceBook(calls)
        val context = GitHubConversationContext("connection", "owner", "repo", "branch", "a".repeat(40), "profile")
        val user = MessageV2(41, 73, 1797072001L)
        val definitions = listOf(AgentToolDefinition("bound-tool"))
        val subject = ChatRepositoryImpl(store)
        suspend fun run(reuse: Boolean, allowed: Boolean, request: String = "continue", selected: GitHubConversationContext? = context) =
            subject.restore(book, selected, user, request, definitions, reuse, allowed, "authorization-revision")
        fun names() = calls.map { it.name }
    }
    @Test fun newTaskRetainsDecisionsAndPolicyWithoutResumeAdmission() = runBlocking<Unit> {
        val f = Fixture()
        f.run(false, true)
        assertEquals(listOf("load", "waits", "policy"), f.names())
        assertEquals("authorization-revision", f.calls.last().arguments[0])
        assertSame(f.definitions, f.calls.last().arguments[1])
    }
    @Test fun resumedExecutionPreservesOrderAndExactRequestIdentity() = runBlocking<Unit> {
        val f = Fixture()
        val request = "Please continue "
        f.run(true, true, request)
        assertEquals(listOf("load", "waits", "time", "remaining", "admit", "policy"), f.names())
        assertEquals(listOf(request, 41, 1797072001L, true), f.calls[2].arguments)
        assertEquals(listOf(request, 41, f.definitions, true), f.calls[3].arguments)
        assertSame(f.definitions, f.calls[3].arguments[2])
        assertSame(f.context, f.calls[1].arguments[2])
        assertEquals(73, f.calls[1].arguments[1])
        assertEquals(listOf(41), f.calls[4].arguments)
    }
    @Test fun disallowedResumeRetainsReadOnlyPolicyWithoutExecutionAdmission() = runBlocking<Unit> {
        val f = Fixture()
        f.run(true, false)
        assertEquals(listOf("load", "waits", "time", "remaining", "policy"), f.names())
        assertEquals(false, f.calls[2].arguments.last())
        assertEquals(false, f.calls[3].arguments.last())
    }
    @Test fun realReportOnlyAndStatusParserPreventExecutionAdmission() = runBlocking<Unit> {
        for (request in listOf("show the full report", "status update", "Analyze and report")) {
            val f = Fixture()
            f.run(true, true, request)
            assertEquals(request, listOf("load", "waits", "time", "remaining", "policy"), f.names())
            assertEquals(true, f.calls[2].arguments.last())
            assertEquals(true, f.calls[3].arguments.last())
        }
    }
    @Test fun missingContextDoesNotLoadDecisionsFromAnotherWorkspace() = runBlocking<Unit> {
        val f = Fixture()
        f.run(true, true, selected = null)
        assertEquals(listOf("time", "remaining", "admit", "policy"), f.names())
    }
    @Test fun absentDecisionStoreStillRetainsBoundPolicy() = runBlocking<Unit> {
        val f = Fixture(false)
        f.run(true, true)
        assertEquals(listOf("time", "remaining", "admit", "policy"), f.names())
    }
    @Test fun decisionSnapshotIsReadOnlyAfterTheSuspendedLoadReturns() = runBlocking<Unit> {
        withTimeout(5000) {
            val f = Fixture()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val loaded = listOf(GitHubChatDecision("loaded"))
            f.store!!.onLoad = { started.complete(Unit); release.await(); f.store.replace(loaded) }
            val worker = async(start = CoroutineStart.UNDISPATCHED) { f.run(true, true) }
            try {
                started.await()
                assertEquals(listOf("load"), f.names())
                release.complete(Unit)
                worker.await()
                assertSame(loaded, f.calls[1].arguments[0])
                assertEquals(listOf("load", "waits", "time", "remaining", "admit", "policy"), f.names())
            } finally {
                release.complete(Unit)
                worker.cancelAndJoin()
            }
        }
    }
    @Test fun loadFailureCannotReachAnyEvidencePolicyMutation() = runBlocking<Unit> {
        val f = Fixture()
        f.store!!.onLoad = { error("controlled load") }
        try {
            f.run(true, true)
            fail("expected load failure")
        } catch (failure: IllegalStateException) {
            assertEquals("controlled load", failure.message)
        }
        assertEquals(listOf("load"), f.names())
    }
    @Test fun cancellationDuringLoadCannotContinueIntoExecutionAdmission() = runBlocking<Unit> {
        withTimeout(5000) {
            val f = Fixture()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            f.store!!.onLoad = { started.complete(Unit); release.await() }
            val worker = launch(start = CoroutineStart.UNDISPATCHED) { f.run(true, true) }
            try {
                started.await()
                worker.cancelAndJoin()
                assertTrue(worker.isCancelled)
                assertEquals(listOf("load"), f.names())
            } finally {
                release.complete(Unit)
                worker.cancelAndJoin()
            }
        }
    }
    @Test fun remainingWorkFailureCannotAdmitExecutionOrRetainLaterPolicy() = runBlocking<Unit> {
        val f = Fixture()
        f.book.failAt = "remaining"
        try {
            f.run(true, true)
            fail("expected remaining-work failure")
        } catch (failure: IllegalStateException) {
            assertEquals("controlled remaining", failure.message)
        }
        assertEquals(listOf("load", "waits", "time", "remaining"), f.names())
    }
}
"""
sources = {
    "ChatRepositoryImpl.kt": wrapper,
    "GitHubTaskContinuity.kt": report_source,
    "ConversationSteering.kt": steering,
    "GitHubConversationContext.kt": "package dev.chungjungsoo.gptmobile.data.github\n" + context + "\n",
    "GitHubBoundaryPorts.kt": ports,
    "AgentToolDefinition.kt": "package dev.chungjungsoo.gptmobile.data.agent\ndata class AgentToolDefinition(val name: String)\n",
    "MessageV2.kt": "package dev.chungjungsoo.gptmobile.data.database.entity\ndata class MessageV2(val id: Int, val chatId: Int, val createdAt: Long)\n",
    "RestoredExecutionPolicyTest.kt": test,
}
for name, value in sources.items():
    (out / name).write_text(value)
classpath = ":".join(str(p) for p in sorted(jars.glob("*.jar")) if not p.name.startswith("ktlint"))
classes = out / "classes"
classes.mkdir(exist_ok=True)
command = ["java", "-Xmx512m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
           "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath,
           "-d", str(classes), *[str(out / name) for name in sources]]
compiled = subprocess.run(command, text=True, capture_output=True)
(out / "compile.log").write_text(compiled.stdout + compiled.stderr)
if compiled.returncode:
    raise SystemExit(compiled.stdout + compiled.stderr)
executed = subprocess.run(["java", "-Xmx256m", "-cp", str(classes) + ":" + classpath,
                          "org.junit.runner.JUnitCore",
                          "dev.chungjungsoo.gptmobile.data.repository.RestoredExecutionPolicyTest"],
                         text=True, capture_output=True)
(out / "test.log").write_text(executed.stdout + executed.stderr)
receipt = {
    "scope": "Exact merged private resumed-policy helper; production reportOnly parser and dependencies, full ConversationSteering, and actual conversation-context constructor. Evidence book, decision persistence, MessageV2/AgentToolDefinition use explicit recording boundary ports.",
    "source_sha256": hashlib.sha256(source.read_bytes()).hexdigest(),
    "original_policy_sha256": hashlib.sha256(original_policy.encode()).hexdigest(),
    "compiled_policy_sha256": hashlib.sha256(policy.encode()).hexdigest(),
    "report_only_members_sha256": hashlib.sha256(report_source.encode()).hexdigest(),
    "production_sources": {str(path.relative_to(repo)): hashlib.sha256(path.read_bytes()).hexdigest()
                           for path in (source, continuity_path, steering_path, context_path, message_path, book_path, decisions_path)},
    "compile_exit": compiled.returncode,
    "test_exit": executed.returncode,
    "negative_control": "removed executionAllowed predicate" if negative else None,
    "negative_control_rejected": executed.returncode != 0 if negative else None,
    "full_android_qualified": False,
    "apk_dex_measured": False,
    "exclusions": ["Full prepareGitHubTaskEvidence coroutine and caller admission", "Actual evidence book algorithms/mutex/persistence", "Actual decision repository load/storage", "Live credentials, GitHub authorization, Android/Room, APK DEX and device behavior"],
    "output": executed.stdout + executed.stderr,
}
(out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
print(executed.stdout + executed.stderr)
raise SystemExit(0 if negative and executed.returncode != 0 else executed.returncode if not negative else 1)
