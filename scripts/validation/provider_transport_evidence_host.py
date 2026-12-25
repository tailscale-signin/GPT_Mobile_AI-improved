#!/usr/bin/env python3
"""Run actual OkHttp transport observations and source-bound terminal capture on the JVM.

Complete transport collectors, failure classification/projection and their JUnit tests
execute with real OkHttp and loopback HTTP. The exact RequestDispatchContext.armHttp
method is compiled with explicit receipt/research/journal/logging boundary ports.
Provider response timing uses its exact DTO declaration. Rate-limit parsing and
incident capture are ports and are not qualified. No external provider, Android
lifecycle/privacy persistence, model inference, TLS negotiation or UI is qualified.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


def sha(raw: bytes) -> str:
    return hashlib.sha256(raw).hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dependencies", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    if out.exists():
        parser.error("Select a new output directory to preserve existing evidence")
    source = out / "source"
    source.mkdir(parents=True)
    manifest = ET.parse(root / "gradle/verification-metadata.xml").getroot()
    for item in manifest.iter():
        item.tag = item.tag.split("}")[-1]
    pins: dict[str, set[str]] = {}
    for artifact in manifest.findall(".//artifact"):
        pins.setdefault(artifact.get("name"), set()).update(item.get("value") for item in artifact.findall("sha256"))
    names = [
        "kotlin-compiler-embeddable-2.4.20.jar", "kotlin-stdlib-2.4.20.jar",
        "kotlin-reflect-1.6.10.jar", "kotlin-script-runtime-2.4.20.jar", "annotations-23.0.0.jar",
        "kotlinx-coroutines-core-jvm-1.11.0.jar", "kotlinx-serialization-core-jvm-1.11.0.jar",
        "kotlinx-serialization-json-jvm-1.11.0.jar", "junit-4.13.2.jar", "hamcrest-core-1.3.jar",
        "okhttp-jvm-5.5.0.jar", "okio-jvm-3.18.2.jar",
    ]
    jars = [(args.dependencies / name).resolve() for name in names]
    for jar in jars:
        if not jar.is_file() or sha(jar.read_bytes()) not in pins.get(jar.name, set()):
            raise ValueError("Dependency differs from repository pins: " + jar.name)
    base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
    testbase = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/"
    receipt = {
        "scope": __doc__, "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "runner_sha256": sha(Path(__file__).read_bytes()), "whole_files": [], "declarations": [], "ports": {},
        "dependencies": {jar.name: sha(jar.read_bytes()) for jar in jars}, "external_requests": False, "loopback_http": True,
    }
    bound = {}

    def read(path):
        raw = (root / path).read_bytes()
        bound[path] = sha(raw)
        return raw.decode()

    def whole(path):
        value = read(path)
        (source / Path(path).name).write_text(value)
        receipt["whole_files"].append({"path": path, "sha256": bound[path]})

    def declaration(path, start, end):
        value = read(base + path)
        selected = value[value.index(start):value.index(end, value.index(start))]
        receipt["declarations"].append({"path": base + path, "sha256": bound[base + path], "start": start, "end": end, "compiled_sha256": sha(selected.encode())})
        return selected

    def header(package):
        return "package dev.chungjungsoo.gptmobile.data." + package + "\n"

    for name in ["HttpAttemptEvidence", "ReadinessHttpTrace", "NetworkFailureKind", "ProviderTransportFailure"]:
        whole(base + "network/" + name + ".kt")
    tests = ["HttpAttemptEvidenceTest", "ReadinessHttpTraceTest", "UnsentHttpAttemptTest", "TlsTransportFailureTest", "HttpBoundaryFailureEvidenceTest", "ReadinessHttpTraceLoopbackTest"]
    for name in tests:
        whole(testbase + "network/" + name + ".kt")
    timing = declaration("network/ProviderResponseTiming.kt", "data class ProviderResponseTiming(", ") {")
    (source / "ProviderResponseTiming.kt").write_text(header("network") + timing + ")\n")
    kind = declaration("diagnostics/RunDiagnosticJournal.kt", "enum class RunDiagnosticKind", "\n\n")
    role = declaration("diagnostics/RunDiagnosticJournal.kt", "enum class RunDiagnosticRole", "\n\n/**")
    (source / "RunDiagnosticKinds.kt").write_text(header("diagnostics") + kind + "\n" + role + "\n")
    arm = declaration("context/RequestDispatchContext.kt", "    fun armHttp() {", "\n    private fun armCurrentHttpTrace")
    (source / "CaptureDispatchContext.kt").write_text(header("context") + """
internal data class CaptureReceipt(val physicalAttemptId:String?, val role:String = "primary")
internal class CaptureDispatchContext(private val runId:String? = "run", private val invocationId:String? = "invocation") {
    val receipts = mutableListOf<CaptureReceipt>()
    val researchTrace:dev.chungjungsoo.gptmobile.data.research.ResearchStageTrace? = null
    val attemptTraces = mutableMapOf<String,dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace>()
    var current:dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace? = null
    private fun armCurrentHttpTrace(trace:dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace?) { current=trace }
""" + arm + "\n}\n")
    ports = {
        "NetworkPorts.kt": header("network") + """
class ProviderServingRouteEvidence
internal enum class UnusedWaitRefusal { UNUSED }
internal data class UnusedHttpFailure(val status:Int, val waitRefusal:UnusedWaitRefusal?)
internal fun transportRateLimitFailure(error:Exception):UnusedHttpFailure? = null
""",
        "DiagnosticPorts.kt": header("diagnostics") + """
import kotlinx.serialization.json.JsonObject
object IssueReportIncidentCapsule {
    enum class ExceptionCaptureSite { OPENAI_ADAPTER_STREAM_CATCH }
    fun exceptionFields(error:Throwable, site:ExceptionCaptureSite):JsonObject = error("Incident capture is outside this fixture")
}
data class CapturedTerminal(val epoch:Long,val name:String,val fields:Map<String,Any?>,val level:String)
object AppLogRecorder {
    var epoch:Long? = 11
    val terminal = mutableListOf<CapturedTerminal>()
    fun operationCaptureEpoch():Long? = epoch
    fun recordCaptured(epoch:Long,tag:String,message:String) {}
    fun recordCapturedEvent(epoch:Long,tag:String,eventName:String,fields:Map<String,Any?>,level:String="I") { terminal += CapturedTerminal(epoch,eventName,fields,level) }
}
object RunDiagnostics { val journal:UnusedJournal? = null }
class UnusedJournal {
    fun record(owner:String,kind:RunDiagnosticKind,role:RunDiagnosticRole,invocationId:String?,physicalAttemptId:String,elapsedMillis:Long):Unit = error("Journal persistence is outside this fixture")
}
""",
        "ResearchPort.kt": header("research") + """
class ResearchStageTrace {
    fun transportPhase(attempt:String,kind:String,elapsed:Long):Unit = error("Research trace is outside this fixture")
    fun transportFinished(attempt:String,successful:Boolean,elapsed:Long):Unit = error("Research trace is outside this fixture")
}
""",
    }
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt["ports"][name] = {"sha256": sha(body.encode()), "scope": "Explicit unavailable boundary; see runner scope"}
    integration = header("context") + """
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind
import org.junit.Assert.*
import org.junit.Test
class TerminalCaptureWiringTest {
    @Test fun terminalCaptureKeepsThePhysicalReceiptAndOriginalCaptureEpoch() {
        AppLogRecorder.terminal.clear()
        AppLogRecorder.epoch=11
        val context=CaptureDispatchContext()
        context.receipts += CaptureReceipt("physical-1")
        context.armHttp()
        val trace=requireNotNull(context.current)
        AppLogRecorder.epoch=12
        trace.mark(RunDiagnosticKind.HTTP_CALL_START)
        trace.mark(RunDiagnosticKind.REQUEST_BODY_END, 71)
        trace.mark(RunDiagnosticKind.RESPONSE_HEADERS)
        trace.completed(true)
        trace.completed(false)
        val event=AppLogRecorder.terminal.single()
        assertEquals(11L,event.epoch)
        assertEquals("PROVIDER_TRANSPORT_TERMINAL",event.name)
        assertEquals("physical-1",event.fields["physicalAttemptId"])
        assertEquals("RESPONSE_HEADERS",event.fields["http_last_observed_phase"])
        assertEquals(71L,event.fields["http_request_body_bytes"])
        assertEquals("COMPLETED",event.fields["transport_outcome"])
        assertEquals("NOT_MEASURED",event.fields["inference_success"])
    }
    @Test fun failedCallIsRetainedButDisabledCaptureAndUnadmittedRequestsCreateNoTerminal() {
        AppLogRecorder.terminal.clear()
        AppLogRecorder.epoch=13
        val context=CaptureDispatchContext()
        context.receipts += CaptureReceipt("physical-2")
        context.armHttp()
        requireNotNull(context.current).failed(java.net.SocketTimeoutException("private endpoint"))
        val event=AppLogRecorder.terminal.single()
        assertEquals("FAILED",event.fields["transport_outcome"])
        assertEquals("W",event.level)
        assertFalse(event.fields.toString().contains("private"))
        AppLogRecorder.epoch=null
        context.armHttp()
        requireNotNull(context.current).completed(true)
        assertEquals(1,AppLogRecorder.terminal.size)
        context.receipts.clear()
        context.armHttp()
        assertNull(context.current)
    }
}
"""
    (source / "TerminalCaptureWiringTest.kt").write_text(integration)
    receipt["fixture_tests_sha256"] = sha(integration.encode())
    classpath = os.pathsep.join(map(str, jars))
    compile_command = ["java", "-Xmx640m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                       "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath, "-d", str(out / "tests.jar")]
    compile_command += list(map(str, sorted(source.glob("*.kt"))))
    compiled = subprocess.run(compile_command, capture_output=True, text=True, timeout=180)
    (out / "compile.log").write_text(compiled.stdout + compiled.stderr)
    receipt["compile_exit"] = compiled.returncode
    receipt["compile_command"] = compile_command
    result = compiled
    if compiled.returncode == 0:
        command = ["java", "--add-modules", "jdk.httpserver", "-Xmx512m", "-cp", str(out / "tests.jar") + os.pathsep + classpath,
                   "org.junit.runner.JUnitCore"] + ["dev.chungjungsoo.gptmobile.data.network." + name for name in tests]
        command += ["dev.chungjungsoo.gptmobile.data.context.TerminalCaptureWiringTest"]
        result = subprocess.run(command, capture_output=True, text=True, timeout=120)
        (out / "tests.log").write_text(result.stdout + result.stderr)
        receipt["test_command"], receipt["test_exit"] = command, result.returncode
    receipt["source_stable"] = all(sha((root / path).read_bytes()) == digest for path, digest in bound.items())
    receipt["status"] = "PASS" if result.returncode == 0 and receipt["source_stable"] else "FAILED"
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(result.stdout + result.stderr)
    return 0 if receipt["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
