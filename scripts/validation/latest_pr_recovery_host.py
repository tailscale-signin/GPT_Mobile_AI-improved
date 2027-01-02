#!/usr/bin/env python3
"""Run scoped recovery JVM tests with the repository's pinned Kotlin dependencies."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
BASE = Path("app/src/main/kotlin/dev/chungjungsoo/gptmobile/data")
TEST = Path("app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github")
G = BASE / "github"
DEPENDENCIES = ROOT / "docs/repairs/evidence/execution-intelligence-2026-12-14/public-diagnosis-integrated/receipt.json"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dependencies", type=Path, required=True)
    parser.add_argument("--receipt", type=Path)
    args = parser.parse_args()
    pins = json.loads(DEPENDENCIES.read_text())["dependencies_sha256"]
    for name, expected in pins.items():
        if sha(args.dependencies / name) != expected:
            raise SystemExit("Dependency digest mismatch: " + name)
    cp = os.pathsep.join(str(args.dependencies / name) for name in sorted(pins))
    scopes = [
        ([G / "GitHubClaimWindows.kt", G / "GitHubClaimBatches.kt", G / "GitHubCandidateBlocks.kt", G / "GitHubAcceptanceRows.kt", BASE / "agent/ReplayJsonBytes.kt", BASE / "agent/ReplayUtf8.kt", TEST / "GitHubClaimWindowsTest.kt"], "GitHubClaimWindowsTest", "digest"),
        ([G / "GitHubCheckSummary.kt", TEST / "GitHubCheckSummaryTest.kt"], "GitHubCheckSummaryTest", ""),
        ([G / "GitHubRepositoryStateStore.kt", BASE / "agent/ReplayUtf8.kt", BASE / "agent/ReplayJsonBytes.kt", TEST / "GitHubClaimStorageTest.kt"], "GitHubClaimStorageTest", "android"),
        ([G / "GitHubDiagnosisLedger.kt", BASE / "agent/ReplayUtf8.kt", TEST / "GitHubDiagnosisLedgerTest.kt"], "GitHubDiagnosisLedgerTest", "digest"),
    ]
    results = []
    with tempfile.TemporaryDirectory() as directory:
        temp = Path(directory)
        book = ROOT / G / "GitHubEvidenceBook.kt"
        declaration = next(line.strip() for line in book.read_text().splitlines() if "fun digest(value: String)" in line)
        digest_port = temp / "EvidenceDigest.kt"
        digest_port.write_text("package dev.chungjungsoo.gptmobile.data.github\nimport dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\ninternal object GitHubEvidenceBook {\n" + declaration + "\n}\n")
        catalog = ROOT / G / "GitHubVerificationCatalog.kt"
        text = catalog.read_text()
        family = ROOT / G / "GitHubOperationFamily.kt"
        family_source = family.read_text()
        family_method = family_source[family_source.index("internal fun String.githubOperationFamily("):family_source.index("internal fun String.isGatewayRepositoryTool(")]

        # Multi-criterion corrections still carry the authoritative review endpoints.
        # Compile the same compact selector, including its real identity and fact filters.
        def section(start, stop):
            offset = text.index(start)
            return text[offset:text.index(stop, offset)]

        selection = (
            section("    private val required =", "    private val internal =") +
            section("    enum class Kind ", "    data class Reservation(") +
            section("    fun claimSelection(", "    /** A retained view") +
            section("    fun identity(row:", "    private fun score(") +
            section("    private fun required(path:", "    fun select(catalog:")
        )
        selection_port = temp / "ClaimSelection.kt"
        selection_port.write_text(
            text[:text.index("/** Select relevant evidence")] + family_method +
            "internal object GitHubVerificationCatalog {\n" + selection + "}\n"
        )
        ports = {
            "AndroidContext.kt": "package android.content\nopen class Context { open val noBackupFilesDir: java.io.File get() = error(\"Android context unavailable\") }\n",
            "Hilt.kt": "package dagger.hilt.android.qualifiers\nannotation class ApplicationContext\n",
            "Inject.kt": "package javax.inject\nannotation class Inject\nannotation class Singleton\n",
            "Vault.kt": "package dev.chungjungsoo.gptmobile.data.security\ninterface SecretVault { suspend fun put(secretRef: String, secret: ByteArray); suspend fun read(secretRef: String): ByteArray?; suspend fun delete(secretRef: String) }\n",
        }
        for name, body in ports.items():
            (temp / name).write_text(body)
        for index, (sources, test, port) in enumerate(scopes):
            extra = [digest_port] if port == "digest" else [temp / name for name in ports] if port == "android" else []
            if test == "GitHubClaimWindowsTest":
                extra.append(selection_port)
            jar = temp / f"tests-{index}.jar"
            subprocess.run(["java", "-Xmx768m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp, "-d", str(jar), *[str(ROOT / p) for p in sources], *map(str, extra)], check=True)
            output = subprocess.check_output(["java", "-Xmx256m", "-cp", str(jar) + os.pathsep + cp, "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.github." + test], text=True)
            print(output, end="")
            results.append({"test": test, "compiler_inputs": {p.name: sha(p) for p in extra}, "boundary": port or "none", "output": output.strip(), "sources": {str(p): sha(ROOT / p) for p in sources}})
    receipt = {"scope": "Scoped host JVM tests. Digest and claim selection declarations are extracted from source. Android/DI/vault types are ports. File storage uses the directory constructor without Android encryption. Full app, network and device integration remain unqualified.", "results": results, "dependency_manifest": str(DEPENDENCIES.relative_to(ROOT)), "catalog_sha256": sha(catalog), "operation_family_sha256": sha(family), "evidence_book_sha256": sha(book), "digest_declaration": declaration}
    if args.receipt:
        args.receipt.parent.mkdir(parents=True, exist_ok=True)
        args.receipt.write_text(json.dumps(receipt, indent=2) + "\n")


if __name__ == "__main__":
    main()
