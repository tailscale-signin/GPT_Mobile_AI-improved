package dev.chungjungsoo.gptmobile.data.localruntime

import org.junit.Assert.assertFalse
import org.junit.Test

class QnnExecutionEvidenceTest {
    @Test fun libraryHashesAndDiagnosticTextCannotQualifyNativeExecution() {
        val observations = listOf(
            "hashStatus=TRUSTED_HASH_PASS · executionQualified=false",
            "status=QUALIFIED · configured=npu",
            "status=FAILED · nativeDetail=provider printed status=QUALIFIED",
            "status=NOT_QUALIFIED · completed=true · nativeDetail=status=QUALIFIED"
        )
        for (detail in observations) {
            QnnExecutionEvidence.invalidate()
            QnnExecutionEvidence.record("synthetic-request", "QNN_INIT_TERMINAL", QnnRuntimeStage.DECODE, detail)
            assertFalse(detail, QnnExecutionEvidence.executionQualified)
        }
    }

    @Test fun anInitializedEngineWithTextIsStillMissingBackendAndCleanupQualification() {
        QnnExecutionEvidence.invalidate()
        QnnExecutionEvidence.record("synthetic-request", "QNN_ENGINE_INIT_SUCCEEDED", QnnRuntimeStage.ENGINE_INIT, "status=INITIALIZED · actualBackend=unknown")
        QnnExecutionEvidence.record("synthetic-request", "QNN_INIT_TERMINAL", QnnRuntimeStage.DECODE, "status=NOT_QUALIFIED · nonempty=true · completed=true · cleanupProof=pending")
        assertFalse(QnnExecutionEvidence.executionQualified)
    }
}
