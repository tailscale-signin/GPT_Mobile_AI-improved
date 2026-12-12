from pathlib import Path
import hashlib,json,subprocess,os,sys,runpy,xml.etree.ElementTree as ET,zipfile

root=Path('/workspace/scratch/5dc2945036c1/repo'); out=Path(sys.argv[1]);out.mkdir();src=out/'source';src.mkdir()
ns=runpy.run_path(str(root/'scripts/validation/github_progress_host.py')); manifest,pins=ns['verification'](root); sha=ns['sha']
deps=Path('/workspace/scratch/511ebbc5a602/dependencies'); jars=[deps/n for n in ns['KOTLIN_JARS']]
serial=deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'
ui=Path('/workspace/scratch/13267f1ef77e/analysis/question-ui-compile')
compose=ns['compose_dependencies'](root,ui,out,manifest,pins)
plugin=next(j for j in compose if j.name=='kotlin-compose-compiler-plugin-embeddable.jar')
for j in jars+[serial]:assert sha(j) in pins[j.name]
extra=[]
for name in ['lifecycle-runtime-compose-android','lifecycle-runtime-android','lifecycle-common-jvm']:
 component=next(c for c in manifest.findall('.//component') if c.get('name')==name and c.get('version')=='2.11.0')
 for a in component.findall('artifact'):
  n=a.get('name'); allowed={p.get('value') for p in a.findall('sha256')}
  if n.endswith('.aar'):
   mod=f'{name}-2.11.0.module'; module=ui/'archives'/mod; assert sha(module) in pins[mod]
   doc=json.loads(module.read_text()); f=next(f for v in doc['variants'] for f in v.get('files',[]) if f['name']==n);ar=ui/'archives'/f['url'];assert sha(ar) in allowed
   dest=out/(name+'.jar')
   with zipfile.ZipFile(ar) as z:dest.write_bytes(z.read('classes.jar'))
   extra.append(dest)
  elif n.endswith('.jar'):
   f=ui/(name+'.jar');assert sha(f) in allowed;extra.append(f)
new=Path('/workspace/scratch/5dc2945036c1/progress-wiring-deps')
for name,artifact in [('lifecycle-viewmodel-android','lifecycle-viewmodel-android-2.11.0.aar'),('hilt-android','hilt-android-2.60.1.aar')]:
 accepted=pins.get('lifecycle-viewmodel.aar' if name.startswith('lifecycle') else artifact);ar=new/artifact;assert sha(ar) in accepted
 dest=out/(name+'.jar')
 with zipfile.ZipFile(ar) as z:dest.write_bytes(z.read('classes.jar'))
 extra.append(dest)
injection=Path('/workspace/scratch/74e717271d70/connection-dependencies/javax.inject-1.jar');assert sha(injection) in pins[injection.name];extra.append(injection)
prefix='app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
paths=[prefix+'data/github/GitHubProgress'+n+'.kt' for n in ['Models','History','Parser','Loader','Links']]+[prefix+'data/github/GitHubApiOrigins.kt',prefix+'presentation/ui/setting/GitHubProgressViewModel.kt',prefix+'data/database/entity/ToolConnection.kt']
hashes={p:sha(root/p) for p in paths}
for p in paths:(src/Path(p).name).write_bytes((root/p).read_bytes())
workspace=(root/prefix/'data/github/GitHubWorkspaceClient.kt').read_text(); context=workspace[workspace.index('data class GitHubRepositoryContext'):workspace.index('\n\n',workspace.index('data class GitHubRepositoryContext'))]
panel_path=prefix+'presentation/ui/setting/GitHubRepositoryStatusPanel.kt';panel=(root/panel_path).read_text()
panel_hash=sha(root/panel_path);context_owner_hash=sha(root/prefix/'data/github/GitHubWorkspaceClient.kt')
def block(start,end):
 p=panel.index(start);return panel[p:panel.index(end,p)]
selected=[block('    val progress by','    val currentPulls by'),block('    val lifecycle =','    LaunchedEffect(connection'),block('    LaunchedEffect(connection, selection, lifecycle) {\n        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { progressModel.observe','    LaunchedEffect(lifecycle)'),block('    val uri =','    var selectedRun by'),block('    fun open(url: String)','    confirmation?.let'),block('        GitHubProgressDashboard(','        Text("Repository tools and live checks"')]
wiring='''package dev.chungjungsoo.gptmobile.presentation.ui.setting
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Column
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.github.*
internal class ExistingCheckOwner { fun refresh() {} }
@Composable
internal fun ProgressPanelWiring(connection:ToolConnection,selection:GitHubRepositoryContext,model:ExistingCheckOwner,refreshPulls:()->Unit,progressModel:GitHubProgressViewModel=hiltViewModel()) {
'''+''.join(selected[:-1])+ '    Column {\n'+selected[-1]+'    }\n}\n'
ports={
'RoomAnnotations.kt':'''package androidx.room
annotation class ColumnInfo(val name:String="",val defaultValue:String="")
annotation class Entity(val tableName:String="",val indices:Array<Index> = [])
annotation class Index(val value:Array<String>,val unique:Boolean=false)
annotation class PrimaryKey
@Target(AnnotationTarget.PROPERTY_GETTER,AnnotationTarget.CONSTRUCTOR) annotation class Ignore
''',
'AuthStoreBoundary.kt':'''package dev.chungjungsoo.gptmobile.data.github
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import kotlinx.serialization.json.JsonObject
class GitHubPublicAuthCoordinator {
 suspend fun accessToken(connection:ToolConnection):String = error("Compile-only account boundary")
 internal suspend fun durableIdentity(connectionUid:String):String = error("Compile-only account boundary")
}
class GitHubRepositoryStateStore {
 suspend fun read(scope:String,key:String):JsonObject?=error("Compile-only encrypted state boundary")
 suspend fun write(scope:String,key:String,value:JsonObject):Unit=error("Compile-only encrypted state boundary")
}
'''+context+'\n',
'ConnectionBoundary.kt':'''package dev.chungjungsoo.gptmobile.data.repository
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
class ToolConnectionRepository { suspend fun getConnection(uid:String):ToolConnection?=error("Compile-only Room boundary") }
''',
'TransportBoundary.kt':'''package dev.chungjungsoo.gptmobile.data.agent.tool
internal class EngineeringApiException(val status:Int,val retryAtEpochMs:Long?):java.io.IOException()
internal class GitHubEngineeringApi {
 suspend fun request(path:String):String = error("Compile-only transport boundary; real owner independently tested")
 suspend fun readRepositoryText(owner:String,repo:String,path:String,revision:String):String = error("Compile-only transport boundary; real owner independently tested")
}
class GitHubEngineeringApiFactory { internal fun createForEndpoint(endpoint:String?,token:suspend ()->String?):GitHubEngineeringApi=error("Compile-only transport factory boundary") }
''',
'HiltComposeBoundary.kt':'''package androidx.hilt.lifecycle.viewmodel.compose
import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
@Composable inline fun <reified VM:ViewModel> hiltViewModel():VM=error("Compile-only Hilt resolution boundary")
''',
'PanelWiring.kt':wiring
}
for n,b in ports.items():(src/n).write_text(b)
cp=os.pathsep.join(map(str,jars)); ui_jar=Path('/workspace/scratch/5dc2945036c1/progress-focused-final/ui.jar')
fullcp=os.pathsep.join([str(ui_jar),cp]+[str(j) for j in compose+extra if j!=plugin])
cmd=['java','-XX:-UsePerfData','-Xmx768m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-classpath',fullcp,'-Xfriend-paths='+str(ui_jar),'-Xplugin='+str(serial),'-Xplugin='+str(plugin),'-d',str(out/'wiring.jar')]+[str(p) for p in sorted(src.glob('*.kt'))]
r=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(r.stdout+r.stderr);print(r.stdout+r.stderr)
receipt={'scope':'Complete progress ViewModel and five data owners, API origin and full ToolConnection DTO; exact new Status panel observation/lifecycle/link/refresh/dashboard-call slices. Real pinned Compose/lifecycle ViewModel and Hilt annotations. Explicit compile-only Room/account/encrypted-store/transport/Hilt-resolution/check-owner ports. No Hilt generation, lifecycle behavior, Android storage or runtime screen execution.', 'compile_exit':r.returncode,'whole_files':hashes,'panel_source_sha256':panel_hash,'context_source_sha256':context_owner_hash,'declaration_sha256':[hashlib.sha256(x.encode()).hexdigest() for x in selected+[context]],'ports':{n:hashlib.sha256(b.encode()).hexdigest() for n,b in ports.items()},'dependency_sha256':{str(j):sha(j) for j in jars+[serial]+compose+extra+[ui_jar]},'runner_sha256':sha(Path(__file__)),'inputs_unchanged':all(sha(root/p)==h for p,h in hashes.items()) and sha(root/panel_path)==panel_hash and sha(root/prefix/'data/github/GitHubWorkspaceClient.kt')==context_owner_hash}
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n');print(json.dumps({'compile_exit':r.returncode,'unchanged':receipt['inputs_unchanged']}));sys.exit(r.returncode)
