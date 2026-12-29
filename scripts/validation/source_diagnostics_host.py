#!/usr/bin/env python3
"""Execute the source-request, readiness, probe-receipt, policy-redaction and progress contracts.

Owners, the actual shared-read broker/retention policy and JUnit tests are compiled
whole. Unused Android/tool DTO and telemetry boundaries are shape-only ports. This
suite does not replace Android repository/session integration, live connector discovery,
or device UI validation.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
from gateway_remaining_jvm import PINS


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dependencies", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if (out / "receipt.json").exists():
        raise SystemExit("Choose a fresh output directory to preserve prior receipts")
    needed = {name: sha for name, sha in PINS.items() if name.startswith(("kotlin-compiler-", "kotlin-stdlib-", "kotlin-reflect-", "kotlin-script-runtime-", "kotlinx-coroutines-core-jvm-", "kotlinx-serialization-core-jvm-", "kotlinx-serialization-json-jvm-", "annotations-", "junit-", "hamcrest-core-"))}
    jars = [args.dependencies / name for name in needed]
    for jar in jars:
        if digest(jar) != needed[jar.name]:
            raise SystemExit("Pinned dependency mismatch: " + jar.name)
    cp = ":".join(map(str, jars))
    base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/"
    tests = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/"
    paths = [root / (base + "data/agent/" + name + ".kt") for name in (
        "SourceAcquisitionIntent", "RequestedSourceCatalog", "SourceDiagnosticObservation",
        "SourceRetrievalProgress", "EffectiveSourcePolicy", "SourceToolPolicyIdentity")]
    paths += [root / (base + "presentation/ui/chat/RetrievalProgressPresentation.kt"),
              root / (base + "data/model/SearchResultOrder.kt"),
              root / (base + "data/agent/tool/SharedToolCallBroker.kt"),
              root / (base + "data/agent/tool/SharedToolRetention.kt"),
              root / (tests + "data/agent/tool/SourceSharedSearchPolicyTest.kt"),
              root / (tests + "data/agent/SourceDiagnosticsRegressionTest.kt"),
              root / (tests + "presentation/ui/chat/RetrievalProgressPresentationTest.kt")]
    ports = {
        "ToolPorts.kt": '''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.*
data class AgentToolDefinition(val name:String)
enum class AgentToolExecutionOwner { CLIENT }
interface AgentTool {
 val definition:AgentToolDefinition
 val searchValidationOwner:Any? get()=null
 val managesExecutionBudget:Boolean get()=false
 val coordinatesChildWork:Boolean get()=false
 suspend fun execute(callId:String, arguments:JsonObject):AgentToolResult
}
interface OwnedAgentTool:AgentTool { val executionOwner:AgentToolExecutionOwner }
object LocalToolTransport { fun inherit(owner:Any, source:Any) {} }
sealed class ToolResultContent {
 data class Text(val text:String):ToolResultContent()
 data class Json(val value:JsonElement):ToolResultContent()
 data class ResourceLinks(val links:List<Resource>):ToolResultContent()
}
data class Resource(val uri:String,val name:String?=null,val mimeType:String?=null)
data class Measurement(val timingSource:String?)
data class Media(val uri:String,val mimeType:String,val sha256:String?)
data class PersonalData(val sourceToolId:String?,val sourceProfileUid:String?,val sourceRef:String?,val sourceConnectionUid:String?,val categories:Set<String> = emptySet(),val sourceRecipients:List<String> = emptyList())
data class Validator(val callId:String,val toolName:String,val schemaHash:String,val sourceHash:String)
data class AgentToolResult(val callId:String,val content:ToolResultContent,val isError:Boolean,
 val executionReceipt:JsonObject?=null,val errorCode:String?=null,val dispatched:Boolean=true,
 val outputBudgetExhausted:Boolean=false,val toolCallBudgetExhausted:Boolean=false,val combinedWorkBudgetExhausted:Boolean=false,
 val statisticsProducerId:String?=null,val sharedResult:Boolean=false,val searchValidationEvidence:Any?=null,
 val repeatAdmissionEvidence:Any?=null,val inventoryPaginationEvidence:Any?=null,
 val traceContent:ToolResultContent?=null,val retainedContent:ToolResultContent?=null,
 val optionalAssistKey:String?=null,val measurement:Measurement?=null,val savedPageReading:JsonObject?=null,
 val assistMetadata:List<JsonObject> = emptyList(),val media:List<Media> = emptyList(),
 val personalData:List<PersonalData> = emptyList(),val admissionValidator:Validator?=null)
''',
        "CrawlHttpCachePort.kt": '''package dev.chungjungsoo.gptmobile.data.crawl
object CrawlHttpCache {
 fun reusable(retrievedAt:Long, httpCache:kotlinx.serialization.json.JsonObject?, now:Long):Boolean =
     error("Page cache policy requires the full broker suite")
}
''',
        "PersonalDataPort.kt": '''package dev.chungjungsoo.gptmobile.data.permissions
class PersonalDataContext : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key:kotlin.coroutines.CoroutineContext.Key<PersonalDataContext>
 fun snapshot():List<dev.chungjungsoo.gptmobile.data.agent.PersonalData> = emptyList()
}
''',
        "ToolGitHubPort.kt": '''package dev.chungjungsoo.gptmobile.data.agent.tool
object GitHubOperationTool {
 fun operationName(name:String):String?=null
 fun immutableRead(name:String, arguments:kotlinx.serialization.json.JsonObject)=false
}
''',
        "MemoryPort.kt": '''package dev.chungjungsoo.gptmobile.data.diagnostics
interface IntelligenceMemoryOwner { fun releaseOptionalMemory():Long }
object IntelligenceMemoryPressure { fun register(owner:IntelligenceMemoryOwner) {} }
''',
        "StatisticsPort.kt": '''package dev.chungjungsoo.gptmobile.data.telemetry.tool
class ToolStatisticsContext(val invocationId:String):kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key:kotlin.coroutines.CoroutineContext.Key<ToolStatisticsContext>
}
'''
    }
    port_paths = []
    for name, content in ports.items():
        path = out / name
        path.write_text(content)
        port_paths.append(path)
    command = ["java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "21", "-classpath", cp, "-d", str(out / "tests.jar"), *map(str, paths + port_paths)]
    compile_result = subprocess.run(command, capture_output=True, text=True, timeout=120)
    (out / "compile.log").write_text(compile_result.stdout + compile_result.stderr)
    if compile_result.returncode:
        raise SystemExit("Compilation failed; see " + str(out / "compile.log"))
    result = subprocess.run(["java", "-Xmx256m", "-cp", str(out / "tests.jar") + ":" + cp,
        "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.agent.SourceDiagnosticsRegressionTest",
        "dev.chungjungsoo.gptmobile.presentation.ui.chat.RetrievalProgressPresentationTest",
        "dev.chungjungsoo.gptmobile.data.agent.tool.SourceSharedSearchPolicyTest"], capture_output=True, text=True, timeout=60)
    (out / "junit.log").write_text(result.stdout + result.stderr)
    matched = re.search(r"OK \((\d+) tests\)", result.stdout)
    if result.returncode or matched is None:
        raise SystemExit("Behavioral tests failed; see " + str(out / "junit.log"))
    receipt = {"scope": __doc__, "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "source_state": "Exact working-tree hashes identify compiled owners; revision is the starting commit.",
        "whole_files": {str(path.relative_to(root)): digest(path) for path in paths},
        "ports": {path.name: digest(path) for path in port_paths},
        "dependencies": needed, "runner_sha256": digest(Path(__file__)), "passed": int(matched.group(1)), "skipped": 0,
        "limitations": ["ChatRepository and ProgressiveToolCatalog Android integration not compiled here", "No live search/crawler provider or device UI claim"]}
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(result.stdout.strip())


if __name__ == "__main__":
    main()
