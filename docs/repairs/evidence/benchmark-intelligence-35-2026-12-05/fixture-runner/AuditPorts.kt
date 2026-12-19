package dev.chungjungsoo.gptmobile.data.audit

data class AppAuditModelBenchmarkBinding(val a: String, val b: String, val c: String, val d: String, val e: String, val f: String, val g: String)
class AppAuditOutcome
class AppAuditRun(val pendingEntries: List<Unit> = emptyList())
class AppAuditModelConfigurationReceipt
class AppAuditModelQualificationException(val code: String, val beforeDispatch: Boolean) : IllegalStateException()
