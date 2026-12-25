#!/usr/bin/env python3
"""Run the recorded gateway evidence scope with pinned dependencies and exact source slices."""
from pathlib import Path
import argparse,hashlib,json,subprocess,xml.etree.ElementTree as E
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repository',type=Path,required=True)
parser.add_argument('--dependencies',type=Path,required=True)
parser.add_argument('--out',type=Path,required=True)
args=parser.parse_args()
r=args.repository.resolve()
o=args.out.resolve()
s=o/'source';s.mkdir(parents=True,exist_ok=True)
b='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
manifest={'scope':'Current gateway failure evidence, cooldown evidence, complete existing six-test class. Exact exception, enum and SHA declarations; local network epoch only has its actual initial atomic state. No HTTP, reporter projection, Room or Android execution.','whole':{},'slices':{}}
def raw(path):
 t=(r/path).read_text();return t
def whole(path):
 p=r/path;(s/p.name).write_bytes(p.read_bytes());manifest['whole'][path]=hashlib.sha256(p.read_bytes()).hexdigest()
def select(path,start,end,prefix,name,suffix=''):
 t=raw(path);v=t[t.index(start):t.index(end,t.index(start))];(s/name).write_text(prefix+v+suffix)
 manifest['slices'][path+':'+start]={'source_sha256':hashlib.sha256(t.encode()).hexdigest(),'slice_sha256':hashlib.sha256(v.encode()).hexdigest()}
for p in ['network/gateway/GatewayCapabilityFailureEvidence.kt','network/LocalServiceCooldownObservation.kt']:
 whole(b+p)
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayCapabilityFailureEvidenceTest.kt')
select(b+'network/gateway/GatewayAPIImpl.kt','internal class GatewayCapabilityDiscoveryException','\nprivate data class GatewayCapabilityDecodeIssue','package dev.chungjungsoo.gptmobile.data.network.gateway\nimport kotlinx.serialization.json.JsonObject\n','GatewayException.kt')
select(b+'network/LocalConnectionPreflight.kt','internal class LocalServiceUnavailableException','\n/** Retries read-only TCP','package dev.chungjungsoo.gptmobile.data.network\nimport java.io.IOException\nimport kotlinx.serialization.json.*\n','LocalException.kt')
select(b+'network/LocalServiceHealth.kt','enum class ConnectionHealth','\n/** DNS is host scoped','package dev.chungjungsoo.gptmobile.data.network\n','ConnectionHealth.kt')
t=raw(b+'network/LocalServiceHealth.kt')
epoch='\n'.join(line for line in t.splitlines() if 'private val epoch = AtomicLong()' in line or 'val networkEpoch: Long get() = epoch.get()' in line)
(s/'Epoch.kt').write_text('package dev.chungjungsoo.gptmobile.data.network\nimport java.util.concurrent.atomic.AtomicLong\ninternal object LocalServiceHealth {\n'+epoch+'\n}\n')
manifest['slices']['local_network_epoch']={'source_sha256':hashlib.sha256(t.encode()).hexdigest(),'slice_sha256':hashlib.sha256(epoch.encode()).hexdigest()}
t=raw(b+'research/ResearchEvidence.kt'); h=next(x for x in t.splitlines() if x.startswith('fun researchHash('))
(s/'Digest.kt').write_text('package dev.chungjungsoo.gptmobile.data.research\nimport java.security.MessageDigest\n'+h+'\n')
manifest['slices']['researchHash']={'source_sha256':hashlib.sha256(t.encode()).hexdigest(),'slice_sha256':hashlib.sha256(h.encode()).hexdigest()}
names=['kotlin-compiler-embeddable-2.4.20','kotlin-stdlib-2.4.20','kotlin-script-runtime-2.4.20','kotlin-reflect-1.6.10','kotlinx-coroutines-core-jvm-1.11.0','kotlinx-serialization-core-jvm-1.11.0','kotlinx-serialization-json-jvm-1.11.0','annotations-23.0.0','junit-4.13.2','hamcrest-core-1.3','ktor-client-core-jvm-3.6.0']
pins={}
for a in E.parse(r/'gradle/verification-metadata.xml').findall('.//{*}artifact'):
 pins.setdefault(a.get('name'),set()).update(h.get('value') for h in a.findall('{*}sha256'))
jars=[args.dependencies.resolve()/(n+'.jar') for n in names]
manifest['dependencies']={}
for p in jars:
 h=hashlib.sha256(p.read_bytes()).hexdigest();assert h in pins.get(p.name,set());manifest['dependencies'][p.name]=h
cp=':'.join(map(str,jars));out=o/'tests.jar'
c=subprocess.run(['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(out),*map(str,s.glob('*.kt'))],text=True,capture_output=True)
(o/'compile.log').write_text(c.stdout+c.stderr);manifest['compile_exit']=c.returncode
if c.returncode==0:
 t=subprocess.run(['java','-Xmx256m','-cp',str(out)+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityFailureEvidenceTest'],text=True,capture_output=True)
 (o/'junit.log').write_text(t.stdout+t.stderr);manifest['test_exit']=t.returncode;print(t.stdout+t.stderr)
else:
 print(c.stdout+c.stderr)
(o/'receipt.json').write_text(json.dumps(manifest,indent=2)+'\n')
raise SystemExit(manifest.get('test_exit',c.returncode))
