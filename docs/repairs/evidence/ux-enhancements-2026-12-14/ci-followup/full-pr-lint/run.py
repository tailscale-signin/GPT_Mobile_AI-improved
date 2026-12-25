#!/usr/bin/env python3
"""Read-only full-PR ktlint evidence; no source formatting or Android compilation."""
import datetime
import hashlib
import json
import os
from pathlib import Path
import subprocess
import time

ROOT=Path('/workspace/scratch/4247bb0f2d63/repo')
OUT=Path(__file__).resolve().parent
BASE='6435462ac6f306d63b720205a9f2aafc33de1e4d'
HEAD='c8b891c14eda2cc9c920ba43858f9ee30d5300ba'
JAR=Path('/workspace/scratch/d3f8f6a481d5/ktlint-1.3.1.jar')
PIN='a9f923be58fbd32670a17f0b729b1df804af882fa57402165741cb26e5440ca1'
sha=lambda data:hashlib.sha256(data).hexdigest()
def git(*args):
 return subprocess.check_output(['git',*args],cwd=ROOT)
def stamp():
 return datetime.datetime.now(datetime.timezone.utc).isoformat()
if sha(JAR.read_bytes())!=PIN:
 raise SystemExit('ktlint does not match CI pinned publisher hash')
workflow=ROOT/'.github/workflows/pr-validation.yml'
if PIN not in workflow.read_text():
 raise SystemExit('CI does not contain the expected ktlint pin')
paths=git('diff','--name-only','--diff-filter=ACMR','-z',BASE,HEAD).decode().split('\0')[:-1]
paths=[p for p in paths if p.endswith(('.kt','.kts'))]
if not paths:
 raise SystemExit('No Kotlin files selected')
source_set=set(paths)
changed=git('diff','--name-only',HEAD).decode().splitlines()
if source_set.intersection(changed):
 raise SystemExit('Selected current sources differ from requested head')
tracked=git('ls-files','-z').decode().split('\0')[:-1]
config_paths=[p for p in tracked if p.rsplit('/',1)[-1]=='.editorconfig']
source_hashes={p:sha((ROOT/p).read_bytes()) for p in paths}
config_hashes={p:sha((ROOT/p).read_bytes()) for p in config_paths}
(OUT/'source-hashes.json').write_text(json.dumps(source_hashes,indent=2,sort_keys=True)+'\n')
(OUT/'files.txt').write_text('\n'.join(paths)+'\n')
meta={
 'schema':'kotlin.full-pr-lint.v1',
 'repository':'tailscale-signin/GPT_Mobile_AI-improved',
 'base':BASE,'source_head':HEAD,'starting_head':git('rev-parse','HEAD').decode().strip(),
 'merge_base':BASE,
 'merge_base_evidence':{'source':'GitHub compare_commits connector','base':BASE,'head':HEAD,'status':'ahead','ahead_by':2104,'behind_by':0,'total_commits':2104,'merge_base':BASE,'returned_file_count':300,'file_list_used':False},
 'selection':'git diff --name-only --diff-filter=ACMR -z BASE HEAD; equivalent to CI BASE...HEAD because independently verified merge base equals BASE; local checkout is shallow',
 'canonical_gate':'scripts/check_changed_kotlin.py',
 'canonical_gate_sha256':sha((ROOT/'scripts/check_changed_kotlin.py').read_bytes()),
 'canonical_selector_sha256':sha((ROOT/'scripts/check_change_size.py').read_bytes()),
 'workflow_sha256':sha(workflow.read_bytes()),
 'file_count':len(paths),
 'app_src_kt_count':sum(p.startswith('app/src/') and p.endswith('.kt') for p in paths),
 'other_kotlin_count':sum(not(p.startswith('app/src/') and p.endswith('.kt')) for p in paths),
 'source_hash_manifest':'source-hashes.json','source_hash_manifest_sha256':sha((OUT/'source-hashes.json').read_bytes()),
 'file_list_sha256':sha((OUT/'files.txt').read_bytes()),
 'format_config_sha256':config_hashes,
 'tool':{'name':'ktlint','version':'1.3.1','path':str(JAR),'sha256':PIN,'verified_against':'CI pinned publisher hash'},
 'java':subprocess.check_output(['java','--version'],stderr=subprocess.STDOUT,text=True).strip(),
 'heap':'768MiB','mode':'READ_ONLY_NO_FORMAT','batch_size':100,
 'scope':'All canonical PR Kotlin inputs, including every changed app/src/**/*.kt; no Android compilation or tests.',
 'started_at_utc':stamp(),'batches':[],'status':'RUNNING'
}
def save():
 (OUT/'receipt.json').write_text(json.dumps(meta,indent=2)+'\n')
save()
exit_code=0
with (OUT/'ktlint.log').open('wb') as log:
 log.write(('Read-only ktlint 1.3.1; base '+BASE+'; source head '+HEAD+'; '+str(len(paths))+' files\n').encode());log.flush()
 for index,start in enumerate(range(0,len(paths),100),1):
  batch=paths[start:start+100]
  command=['java','-Xmx768m','-jar',str(JAR),*batch]
  t=time.monotonic()
  try:
   result=subprocess.run(command,cwd=ROOT,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=180)
   code=result.returncode;output=result.stdout
  except subprocess.TimeoutExpired as failure:
   code=124;output=(failure.stdout or b'')+b'\nLINT PROCESS TIMEOUT\n'
  log.write(('Batch '+str(index)+': '+str(len(batch))+' files\n').encode())
  log.write(output)
  if output and not output.endswith(b'\n'):log.write(b'\n')
  log.write(('Batch '+str(index)+' exit code: '+str(code)+'\n').encode());log.flush()
  meta['batches'].append({'batch':index,'file_offset':start,'file_count':len(batch),'exit_code':code,'elapsed_seconds':round(time.monotonic()-t,3),'output_sha256':sha(output),'command':command[:4]+['<files.txt entries '+str(start+1)+'..'+str(start+len(batch))+'>']})
  if code:exit_code=1
  save()
  print(json.dumps({'batch':index,'files':len(batch),'exit_code':code,'elapsed_seconds':meta['batches'][-1]['elapsed_seconds']}),flush=True)
  # Enumerate all failures even if an earlier canonical-sized batch failed.
  # Each ktlint invocation and input order matches the gate; only fail-fast differs.
 after={p:sha((ROOT/p).read_bytes()) for p in paths}
 after_configs={p:sha((ROOT/p).read_bytes()) for p in config_paths}
 meta['source_mismatches']=[p for p in paths if after[p]!=source_hashes[p]]
 meta['format_config_mismatches']=[p for p in config_paths if after_configs[p]!=config_hashes[p]]
 meta['inputs_unchanged']=not meta['source_mismatches'] and not meta['format_config_mismatches']
 if not meta['inputs_unchanged']:exit_code=1
 meta['exit_code']=exit_code
 meta['status']='PASSED' if exit_code==0 else 'FAILED'
 meta['finished_at_utc']=stamp()
 meta['ending_head']=git('rev-parse','HEAD').decode().strip()
 meta['runner_sha256']=sha(Path(__file__).read_bytes())
 log.write(('Final status: '+meta['status']+'; exit code: '+str(exit_code)+'; source inputs unchanged: '+str(meta['inputs_unchanged'])+'\n').encode());log.flush()
meta['log']='ktlint.log';meta['log_sha256']=sha((OUT/'ktlint.log').read_bytes())
save()
print(json.dumps({'status':meta['status'],'exit_code':exit_code,'files':len(paths),'app_src_kt':meta['app_src_kt_count'],'inputs_unchanged':meta['inputs_unchanged']}),flush=True)
raise SystemExit(exit_code)
