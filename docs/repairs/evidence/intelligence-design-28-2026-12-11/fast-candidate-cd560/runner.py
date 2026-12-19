from pathlib import Path
import hashlib,json,subprocess,time,datetime,re
root=Path('/workspace/scratch/1c5a67bcb746/repo');out=Path(__file__).resolve().parent

def git(*args):return subprocess.check_output(['git',*args],cwd=root)
def snapshot():
 return {name.decode():hashlib.sha256((root/name.decode()).read_bytes()).hexdigest() for name in git('ls-files','-z').split(b'\0') if name and (root/name.decode()).is_file()}
if git('status','--porcelain').strip():raise SystemExit('Refuse non-clean source')
source=git('rev-parse','HEAD').decode().strip();before=snapshot();started=datetime.datetime.now(datetime.timezone.utc).isoformat();t=time.monotonic()
command=['bash','scripts/validate-local.sh','fast'];log=out/'fast.log'
with log.open('wb') as stream: rc=subprocess.run(command,cwd=root,stdout=stream,stderr=subprocess.STDOUT).returncode
ending=git('rev-parse','HEAD').decode().strip();after=snapshot();changed=sorted(p for p in before.keys()|after.keys() if before.get(p)!=after.get(p));text=log.read_text(errors='replace')
tests=[int(v) for v in re.findall(r'^Ran (\d+) tests? in ',text,re.M)];skipped=[int(v) for v in re.findall(r'^OK \(skipped=(\d+)\)',text,re.M)]
receipt={'schema':'intelligence.final-fast.v1','scope':'Canonical host-only fast gate after concurrent integration; no full Android/device/live-provider/end-to-end/publication qualification','source_revision':source,'ending_source_revision':ending,'started_utc':started,'elapsed_seconds':round(time.monotonic()-t,2),'command':command,'exit_code':rc,'source_hashes':before,'changed_inputs':changed,'test_summary':{'reported':tests,'skipped':skipped},'runner':{'path':str(Path(__file__)),'sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest()},'log':{'path':str(log),'sha256':hashlib.sha256(log.read_bytes()).hexdigest()},'outcome':'PASSED' if rc==0 and not changed and source==ending else 'FAILED'}
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
print(json.dumps({k:v for k,v in receipt.items() if k not in ['source_hashes']}))
raise SystemExit(0 if receipt['outcome']=='PASSED' else 1)
