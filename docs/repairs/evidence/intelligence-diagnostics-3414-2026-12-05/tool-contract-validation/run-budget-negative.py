#!/usr/bin/env python3
"""Deliberate negative control: disconnect only retained nested-string character charging.

No Android/Room execution or full ProgressiveToolCatalog execution is claimed.
The diagnostic tests use whole production files plus the complete actual archive
codec object. The catalog harness compiles exact definition/canonicalization and
validator declarations with throwing ports for unrelated action projections.
The production ProgressiveToolCatalogRecoveryTest remains a hosted Android gate.
"""
from pathlib import Path
import argparse, hashlib, json, subprocess

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--repo', required=True, type=Path)
p.add_argument('--tools', required=True, type=Path)
p.add_argument('--out', required=True, type=Path)
p.add_argument('--baseline', action='store_true')
p.add_argument('--baseline-ref', default='8be2fb0298c038efd6ac506fda2bc6568310f4fe')
a=p.parse_args(); a.out.mkdir(parents=True,exist_ok=True)
src=a.out/'sources'; src.mkdir(exist_ok=True)
for f in src.glob('*.kt'): f.unlink()
source_hashes={}; whole=[]; slices=[]; ports=[]
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
changed={base+'agent/ProgressiveToolCatalog.kt',base+'diagnostics/DiagnosticStoredValue.kt',base+'diagnostics/ChatDebugRedactor.kt'}
def read(path):
 b=subprocess.check_output(['git','-C',str(a.repo),'show',a.baseline_ref+':'+path]) if a.baseline and path in changed else (a.repo/path).read_bytes()
 if path == base+'diagnostics/DiagnosticStoredValue.kt':
  text=b.decode()
  start=text.index('                if (retained.content.length > available) {')
  end=text.index('            } else {\n                value', start)
  text=text[:start]+'                retained\n'+text[end:]
  b=text.encode()
 source_hashes[path]=hashlib.sha256(b).hexdigest(); return b.decode()
def part(path,name,fn,scope):
 s=fn(read(path)); (src/name).write_text(s)
 slices.append({'path':path,'compiled':name,'sha256':hashlib.sha256(s.encode()).hexdigest(),'scope':scope})
def add(path):
 (src/Path(path).name).write_text(read(path));whole.append(path)
def between(s,start,end): return s[s.index(start):s.index(end,s.index(start))]
def header(pkg): return 'package dev.chungjungsoo.gptmobile.data.'+pkg+'\nimport kotlinx.serialization.json.*\n'
for n in ('DiagnosticStoredValue','ChatDebugRedactor','DiagnosticJson','DiagnosticSemanticFields'):
 add(base+'diagnostics/'+n+'.kt')
for n in ('DiagnosticStoredValueTest','ChatDebugRedactorTest'):
 add(test+'diagnostics/'+n+'.kt')
part(base+'chat/ArchivedTextCodec.kt','ArchivedTextCodec.kt',lambda s: '\n'.join(l for l in s[:s.index('\nfun MessageV2.')].splitlines() if not l.startswith('import dev.chungjungsoo.gptmobile.data.database.entity.'))+'\n','Complete production ArchivedTextCodec object; Room entity extensions omitted')
add(base+'agent/CompiledToolContract.kt')
part(base+'agent/AgentContracts.kt','AgentDefinitions.kt',lambda s:header('agent')+between(s,'data class AgentToolWorkflowLink(','data class AgentToolResult('),'Complete definition, capability, workflow-link and projection DTOs')
part(base+'agent/AgentContractValidation.kt','AgentContractVersion.kt',lambda s:header('agent')+between(s,'data class AgentContractVersion(', '/** Shared by direct'),'Complete actual version declaration')
part(base+'agent/ToolArgumentValidator.kt','ToolArgumentValidator.kt',lambda s:header('agent')+'internal object ToolArgumentValidator {\n'+next(l for l in s.splitlines() if l.strip().startswith('fun errors(arguments:'))+'\n'+between(s,'    internal fun encodedDiscoveryNames(', '    private fun discoveryCorrection(')+s[s.index('    private fun validate('):s.rfind('\n}')]+ '\n}\n','Exact validator errors entry, encodedDiscoveryNames, and bounded validation delegation')

def catalog(s):
 definition=between(s,'    override val definition = AgentToolDefinition(', '    @Synchronized\n    internal fun restoreCompletedPhase(').replace('override val definition','val definition',1)
 method=between(s,'    /** Normalize bounded local discovery aliases', '    /** Split an invalid local action selection')
 return header('agent')+'''internal class ProgressiveToolCatalog(definitions: List<AgentToolDefinition>) {
    private val githubMode = false
'''+next(l for l in s.splitlines() if l.strip().startswith('private val candidates ='))+'\n'+'''    private val advertisedSelectorContracts = emptyMap<String, Pair<String, String>>()
    private val schemaProjections = UnexercisedActionProjection()
    private fun resolveName(name: String): String = error("Unexercised read-action alias")
    private fun contractFingerprint(tool: AgentToolDefinition): String = error("Unexercised scalar-name fingerprint")
    private fun presented(tool: AgentToolDefinition): AgentToolDefinition = error("Unexercised scalar-name projection")
    companion object {
'''+next(l for l in s.splitlines() if 'const val NAME = ' in l)+'\n    }\n'+definition+method+'}\n'
part(base+'agent/ProgressiveToolCatalog.kt','ProgressiveToolCatalog.kt',catalog,'Exact source definition, candidate visibility filter, canonicalArguments and NAME. Constructor/planner/execute not compiled. Unused action projection/previous scalar selector ports throw.')
port_text={
'CatalogPorts.kt':header('agent')+'''internal class UnexercisedActionProjection { fun project(tool: AgentToolDefinition, action: String): AgentToolDefinition? = error("Unexercised backend projection") }
internal object RepositoryToolHint { val schema: JsonObject get() = error("Unexercised repository-hint schema") }
''',
'OperationPort.kt':header('agent.tool')+'''internal object GitHubOperationTool { fun operationName(name: String): String? = error("Unexercised backend alias") }
'''
}
for name,s in port_text.items(): (src/name).write_text(s); ports.append({'file':name,'sha256':hashlib.sha256(s.encode()).hexdigest()})
host=Path(__file__).with_name('DiscoveryArgumentsHostTest.kt')
(src/host.name).write_bytes(host.read_bytes())
classpath=':'.join(str(x) for x in sorted(a.tools.glob('*.jar')) if x.name!='ktlint.jar')
compile=['java','-Xmx768m','-cp',classpath,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',classpath,'-d',str(a.out/'tests.jar')]+[str(x) for x in src.glob('*.kt')]
cr=subprocess.run(compile,capture_output=True,text=True); (a.out/'compile.log').write_text(cr.stdout+cr.stderr)
run=['java','-Xmx256m','-cp',str(a.out/'tests.jar')+':'+classpath,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticStoredValueTest','dev.chungjungsoo.gptmobile.data.diagnostics.ChatDebugRedactorTest','dev.chungjungsoo.gptmobile.data.agent.DiscoveryArgumentsHostTest']
rr=subprocess.run(run,capture_output=True,text=True) if cr.returncode==0 else None
out=rr.stdout+rr.stderr if rr else 'Compilation failed; see compile.log\n'
(a.out/'junit.log').write_text(out)
receipt={'scope':__doc__,'source_revision':subprocess.check_output(['git','-C',str(a.repo),'rev-parse','HEAD'],text=True).strip(),'baseline':a.baseline,'baseline_ref':a.baseline_ref if a.baseline else None,'source_sha256':source_hashes,'whole_files':whole,'declaration_slices':slices,'throwing_ports':ports,'host_test_sha256':hashlib.sha256(host.read_bytes()).hexdigest(),'harness_sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),'compiler':'Kotlin 2.4.20','compiler_sha256':hashlib.sha256((a.tools/'kotlin-compiler-embeddable-2.4.20.jar').read_bytes()).hexdigest(),'compile_command':compile,'test_command':run,'compile_exit':cr.returncode,'test_exit':rr.returncode if rr else None,'junit':out}
(a.out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
print(out)
if cr.returncode: print(cr.stdout+cr.stderr)
raise SystemExit(cr.returncode or (rr.returncode if rr else 1))
