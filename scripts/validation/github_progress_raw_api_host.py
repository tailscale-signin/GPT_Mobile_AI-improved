#!/usr/bin/env python3
"""Compile the real raw-report API and execute bounded-read/cache regressions.

The full API, session caches, scheduler, circuit, response cache, rate-limit
manager and failure policy run with real publisher-pinned OkHttp/JSON/coroutines.
Only HTTP responses are injected. Exact read-retry type and digest/API-version
slices retain source identities. Unprotected-context, memory-observer and unused
state-persistence/GraphQL/write boundaries are explicit host ports. This does
not qualify real network/TLS, Android privacy/Keystore, full-app integration or
release readiness. The production Android memory gate is unchanged.
"""
from pathlib import Path
import argparse
import hashlib
import json
import os
import subprocess
import sys
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--transport-dependencies', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
out = args.out.resolve()
out.mkdir(parents=True)
src = out / 'source'
src.mkdir()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
names = ['agent/tool/GitHubEngineeringApi', 'agent/tool/EngineeringRetryDeadline',
         'github/GitHubApiOrigins', 'github/GitHubSessionCaches', 'github/GitHubResponseCache',
         'github/GitHubRateLimitManager', 'github/GitHubCooldownActive', 'github/GitHubRefAvailability',
         'github/GitHubReadValidation', 'github/GitHubRequestScheduler', 'github/GitHubRequestCircuit', 'github/GitHubFailurePolicy',
         'network/ProviderRetryPolicy', 'network/NetworkFailureKind', 'network/LocalPrivacyPolicyRejection']
files = [base + n + '.kt' for n in names]
files += ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubEngineeringRawFileTest.kt']
sha = lambda p: hashlib.sha256(p.read_bytes()).hexdigest()
hashes = {f:sha(root/f) for f in files}
for f in files: (src/Path(f).name).write_bytes((root/f).read_bytes())

def slice_file(path, start, end):
    text = (root/base/path).read_text(); hashes[base+path] = sha(root/base/path)
    return text[text.index(start):text.index(end, text.index(start))]
read_retry = slice_file('github/GitHubReadRetry.kt', 'internal object GitHubReadRetry', '\n    fun retryAfterMillis(') + '\n}\n'
digest = next(x.strip() for x in (root/base/'github/GitHubRepositoryStateStore.kt').read_text().splitlines() if 'fun digest(value: String)' in x)
hashes[base+'github/GitHubRepositoryStateStore.kt'] = sha(root/base/'github/GitHubRepositoryStateStore.kt')
api_version = next(x.strip() for x in (root/base/'github/GitHubWorkspaceClient.kt').read_text().splitlines() if 'const val API_VERSION' in x)
hashes[base+'github/GitHubWorkspaceClient.kt'] = sha(root/base/'github/GitHubWorkspaceClient.kt')
ports = {
'JsonBoundary.kt': '''package org.json
class JSONObject {
    constructor() { error("Unexercised write/GraphQL body boundary") }
    constructor(value:String) { error("Unexercised write account read boundary") }
    fun getLong(name:String):Long = error("Unexercised write account read boundary")
    fun put(name:String,value:Any?):JSONObject = error("Unexercised write/GraphQL body boundary")
    companion object { val NULL:Any = Any() }
}
''',
'PrivacyBoundary.kt': '''package dev.chungjungsoo.gptmobile.data.privacy
object PrivacyModeStore { fun requireUnprotectedTransport() {} }
internal class UnverifiedServiceTransport:IllegalStateException()
''',
'NetworkBoundary.kt': '''package dev.chungjungsoo.gptmobile.data.network
class CapturedRequestPrivacy { companion object { fun capture(context:kotlin.coroutines.CoroutineContext)=CapturedRequestPrivacy() } }
class FixtureConversation(val enabled:Boolean=false)
class FixturePolicy { val conversation:FixtureConversation?=null; fun recheckAuthorization() {} }
object ConversationPrivacyHttp { fun policy(request:okhttp3.Request)=FixturePolicy() }
internal class PrivateMetadataDenied:java.io.IOException()
''',
'MemoryBoundary.kt': '''package dev.chungjungsoo.gptmobile.data.diagnostics
fun interface IntelligenceMemoryOwner { fun releaseOptionalMemory():Long }
object IntelligenceMemoryPressure { fun register(owner:IntelligenceMemoryOwner) {} }
''',
'GitHubBoundary.kt': '''package dev.chungjungsoo.gptmobile.data.github
import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.io.IOException
class GitHubRepositoryStateStore { companion object { ''' + digest + ''' } }
object GitHubPersistedRanking { fun clear() {} }
object GitHubWorkspaceClient { ''' + api_version + '''
fun segment(value:String)=java.net.URLEncoder.encode(value,"UTF-8").replace("+","%20") }
internal object GitHubRetryAllowance { class OperationScope { fun observed(target:String,status:Int,claim:Int?):Unit = error("Unexercised retry allowance boundary") } }
internal class GitHubRequestRejected(val status:Int):java.io.IOException()
internal suspend fun collectGitHubHealth(read:suspend (String?)->JsonObject):JsonObject = error("Unexercised GraphQL health boundary")
internal val gitHubPullRequestHealthQuery:String get() = error("Unexercised GraphQL health boundary")
''' + read_retry
}
for name,body in ports.items(): (src/name).write_text(body)
deps = args.dependencies.resolve()
transport = args.transport_dependencies.resolve()
jar_names = ['kotlin-compiler-embeddable-2.4.20.jar','kotlin-stdlib-2.4.20.jar','kotlin-reflect-1.6.10.jar','kotlin-script-runtime-2.4.20.jar','kotlinx-coroutines-core-jvm-1.11.0.jar','kotlinx-serialization-core-jvm-1.11.0.jar','kotlinx-serialization-json-jvm-1.11.0.jar','annotations-23.0.0.jar','junit-4.13.2.jar','hamcrest-core-1.3.jar']
jars=[deps/n for n in jar_names]+[transport/n for n in ['okhttp-jvm-5.5.0.jar','okio-jvm-3.18.2.jar','javax.inject-1.jar','ktor-http-jvm-3.6.0.jar','ktor-utils-jvm-3.6.0.jar','ktor-io-jvm-3.6.0.jar','kotlinx-io-core-jvm-0.9.1.jar','kotlinx-io-bytestring-jvm-0.9.1.jar','slf4j-api-2.0.19.jar']]
tree=ET.parse(root/'gradle/verification-metadata.xml').getroot()
for n in tree.iter(): n.tag=n.tag.split('}')[-1]
pins={}
for a in tree.findall('.//artifact'): pins.setdefault(a.get('name'),set()).update(n.get('value') for n in a.findall('sha256'))
for j in jars: assert sha(j) in pins[j.name],j
cp=os.pathsep.join(map(str,jars))
cmd=['java','-XX:-UsePerfData','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-classpath',cp,'-d',str(out/'tests.jar')]+[str(p) for p in sorted(src.glob('*.kt'))]
c=subprocess.run(cmd,cwd=root,capture_output=True,text=True); (out/'compile.log').write_text(c.stdout+c.stderr); print(c.stdout+c.stderr)
passed=False
if c.returncode==0:
 r=subprocess.run(['java','-XX:-UsePerfData','-Xmx256m','-cp',str(out/'tests.jar')+os.pathsep+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringRawFileTest'],cwd=root,capture_output=True,text=True)
 (out/'junit.log').write_text(r.stdout+r.stderr); print(r.stdout+r.stderr); passed=r.returncode==0
receipt={'scope':'Complete raw-media EngineeringApi owner, real OkHttp intercepted responses, actual session caches/scheduler/circuit/response cache/rate-limit policy. Exact ReadRetry scope/type declarations and digest/API constant slices. Unprotected-context, memory observer, unused state persistence/graph/account-write boundaries are explicit host ports. No real network/TLS, Android privacy/Keystore or production app qualification.', 'whole_files':{f:hashes[f] for f in files},'declaration_sources':{f:v for f,v in hashes.items() if f not in files},'runner_sha256':sha(Path(__file__)),'ports':{n:hashlib.sha256(b.encode()).hexdigest() for n,b in ports.items()},'dependencies':{j.name:sha(j) for j in jars},'compiled':c.returncode==0,'passed':passed,'inputs_unchanged':all(sha(root/f)==v for f,v in hashes.items())}
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
sys.exit(0 if passed and receipt['inputs_unchanged'] else 1)
