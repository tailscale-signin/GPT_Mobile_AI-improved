for n in ['DurableTransitionJournal','ToolBatchCheckpoint','GitHubProviderReplayEvidence']:
 add(base+'agent/'+n+'.kt')
for n in ['ResearchTaskStore','ResearchTaskIndex','ResearchAttempt','ResearchAtomicFiles','ResearchStorageGate','ResearchResumePolicy','ResearchRecoveryEvidence']:
 add(base+'research/'+n+'.kt')
add(base+'network/GitHubProviderCheckpoint.kt')
add(base+'github/GitHubBranchTransition.kt')
add('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskIndexTest.kt')
add('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/OriginalToolCallCheckpointTest.kt')
part(base+'agent/GitHubToolHandoff.kt','ToolHandoffReceipt.kt',lambda s:s[:s.index('internal object GitHubToolHandoff')],'Complete original invocation, source, projection and semantics receipt DTO')
part(base+'agent/GatewayOutcomeRecovery.kt','GatewayOutcomeRecovery.kt',lambda s:header('agent')+'internal object GatewayOutcomeRecovery {\n'+''.join(l+'\n' for l in s.splitlines() if any(v in l for v in ['const val ERROR_CODE =','const val LEGACY_CATEGORY =']))+between(s,'    fun requiresReconciliation(', '    /** Read persisted task')+'}\n','Exact unknown remote outcome classifier')
part(base+'agent/CombinedWorkPlan.kt','CombinedDigest.kt',lambda s:header('agent')+'import java.security.MessageDigest\n'+s[s.index('internal fun combinedDigest('):],'Exact task binding digest')
part(base+'research/ResearchEvidence.kt','ResearchJson.kt',lambda s:header('research')+between(s,'fun JsonObject.text(', 'fun researchHash('),'Exact research JSON fields used by retained body GC')
part(base+'research/ResearchEvidenceManifest.kt','ResearchEvidenceManifest.kt',lambda s:s[:s.index('/** Callers first')],'Exact durable manifest and immutable evidence DTOs; unrelated merge not exercised')
part(base+'agent/tool/GitHubDecisionTool.kt','GitHubDecisionTool.kt',lambda s:header('agent.tool')+'internal object GitHubDecisionTool {\n'+''.join(l+'\n' for l in s.splitlines() if 'const val NAME ' in l or 'const val PENDING ' in l)+'}\n','Exact decision tool/pending constants')
ports['AtomicFile.kt']='''package android.util
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
/** JVM boundary port: real fd.sync and atomic rename, not Android certification. */
class AtomicFile(val baseFile: File) {
 private val newer = File(baseFile.path + ".new")
 private val backup = File(baseFile.path + ".bak")
 fun startWrite(): FileOutputStream { baseFile.parentFile?.mkdirs(); return FileOutputStream(newer) }
 fun finishWrite(output: FileOutputStream) { output.fd.sync(); output.close(); Files.move(newer.toPath(), baseFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
 fun failWrite(output: FileOutputStream) { output.close(); newer.delete() }
 fun openRead(): FileInputStream { if (backup.exists()) Files.move(backup.toPath(),baseFile.toPath(),StandardCopyOption.REPLACE_EXISTING); if(newer.exists() && baseFile.exists())newer.delete(); return FileInputStream(baseFile) }
 fun delete() { baseFile.delete(); newer.delete(); backup.delete() }
}
'''
ports['RobolectricRunner.kt']='''package org.robolectric
class RobolectricTestRunner(test: Class<*>) : org.junit.runners.BlockJUnit4ClassRunner(test)
'''
ports['Config.kt']='''package org.robolectric.annotation
annotation class Config(val manifest: String = "", val sdk: IntArray = []) { companion object { const val NONE = "" } }
'''
ports['HeapWorkGate.kt']='''package dev.chungjungsoo.gptmobile.data.diagnostics
internal object JavaHeapWorkGate { suspend fun <T> run(operation: String, minimumHeadroomBytes: Long? = null, estimatedAllocationBytes: Long? = null, block: suspend () -> T): T = block() }
'''
ports['RecoveryFailureBoundary.kt']=header('agent')+'''internal class ProviderRecoveryFailure(val code: String, val original: JsonObject? = null, val correlation: JsonObject = JsonObject(emptyMap())) : IllegalStateException(code) {
 companion object { fun require(condition: Boolean, code: String, correlation: JsonObject = JsonObject(emptyMap())) { if (!condition) throw ProviderRecoveryFailure(code, correlation=correlation) } }
}
'''
ports['UnexercisedResearchEvidence.kt']=header('research')+'''
data class ResearchSource(val id: String, val versionId: String, val passage: String, val publicCapture: Boolean, val retrievalReceipt: String, val engines: List<String>, val providerReceipts: List<String>, val readable: Boolean)
data class ResearchClaim(val sourceId: String, val quote: String, val verdict: String, val exactQuoteVerified: Boolean)
data class ResearchSnapshot(val task: String, val sources: List<ResearchSource>, val claims: List<ResearchClaim>, val phase: String, val updatedAt: Long) {
 fun json():JsonObject = error("Unexercised evidence projection")
 companion object { fun parse(value: JsonObject):ResearchSnapshot? = error("Unexercised evidence decoding") }
}
data class ResearchSession(val runId: String, val chatId: Int, val snapshot: ResearchSnapshot, val turnId: String = runId, val authority: String = "legacy")
fun ResearchSnapshot.evidenceRevisionDigest():String = error("Unexercised corpus digest")
fun richestResearchSnapshot(snapshots:List<ResearchSnapshot>):ResearchSnapshot? = error("Unexercised corpus merge")
'''
ports['UnexercisedDelivery.kt']=header('research.delivery')+'@kotlinx.serialization.Serializable data class ResearchDeliveryReceipt(val unused: String = "")\n'
for n,s in ports.items():(src/n).write_text(s)
part(base+'agent/GitHubToolHandoff.kt','GitHubToolHandoff.kt',lambda s:header('agent')+'internal object GitHubToolHandoff {\n'+between(s,'    fun pending(', '    /** Durable or reconciled')+'}\n','Exact pending protected handoff classifier')
part(base+'agent/AgentContractValidation.kt','AgentContractValidation.kt',lambda s:header('agent')+'internal object AgentContractValidation {\n'+between(s,'    fun receipt(', '    /** Refuse malformed')+'}\n','Exact restored receipt normalization/identity guard')
part(base+'agent/ToolFailureMetadata.kt','ToolFailureMetadata.kt',lambda s:header('agent')+'internal object ToolFailureMetadata {\n'+next(l for l in s.splitlines() if 'private val unavailableCode ' in l)+'\n'+between(s,'    fun normalize(', '    fun classify(')+s[s.index('    private fun text('):s.rfind('\n}')]+ '\n fun classify(error:Throwable):String = error("Unexercised unclassified network failure")\n}\n','Exact explicit error normalization; unrelated network classification throws')
part(base+'agent/ToolResultEnvelope.kt','EnvelopeError.kt',lambda s:header('agent')+between(s,'    fun error(', '    fun encode(').replace('    fun error(', 'internal fun ToolResultEnvelope.error('),'Exact error result constructor')
add(base+'agent/GitHubInvocationReceipt.kt')
ports['RetryAllowanceDeletion.kt']=header('github')+'internal object GitHubRetryAllowance { fun delete(file: java.io.File) { android.util.AtomicFile(file).delete() } }\n'
(src/'RetryAllowanceDeletion.kt').write_text(ports['RetryAllowanceDeletion.kt'])
