import concurrent.futures,json,pathlib,re,subprocess,sys,time
root=pathlib.Path('/workspace/scratch/8d9a3890e6da/repo')
out=pathlib.Path('/workspace/scratch/8d9a3890e6da/gateway-collaboration-host')
python='/workspace/scratch/9c85f625932e/intake/gateway-test-venv/bin/python'
patterns=['test_gateway_operator_work.py','test_gateway_schedule_recovery.py','test_gateway_artifact_resume.py','test_gateway_workspace_outputs.py','test_gateway_engineering_retention.py','test_gateway_streaming_history.py','test_gateway_desktop_workspaces.py','test_gateway_workspace_intelligence.py','test_gateway_worker_contracts.py','test_gateway_workspace_lifecycle.py','test_gateway_workspace_discovery.py','test_gateway_workspace_board.py','test_gateway_workspace_evidence.py','test_gateway_workspace_http.py','test_gateway_workspace_commands.py','test_gateway_workspace_integration_privacy.py','test_gateway_inference_resources.py','test_gateway_admission_diagnostics.py','test_gateway_memory_dispatch_fences.py','test_gateway_scheduler_recovery.py','test_gateway_selected_execution.py','test_gateway_control_settings.py','test_gateway_saved_work_admission.py']
def run(pattern):
 start=time.monotonic()
 command=[python,'-c',"import sys;sys.path.insert(0,'gateway');import unittest;unittest.main(module=None)",'discover','-v','-s','gateway/tests','-p',pattern]
 try:
  result=subprocess.run(command,cwd=root,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,timeout=150)
  log=result.stdout; code=result.returncode
 except subprocess.TimeoutExpired as e:
  log=str(e.stdout or '')+'\nSUITE TIMEOUT';code=124
 (out/(pattern+'.log')).write_text(log)
 summary=[line for line in log.splitlines() if line.startswith(('Ran ','OK','FAILED'))]
 record=dict(suite=pattern,exit_code=code,elapsed_seconds=round(time.monotonic()-start,3),summary=summary)
 print(json.dumps(record),flush=True)
 return record
with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
 results=list(pool.map(run,patterns))
(out/'gateway-regressions.json').write_text(json.dumps(results,indent=2))
sys.exit(any(row['exit_code'] for row in results))
