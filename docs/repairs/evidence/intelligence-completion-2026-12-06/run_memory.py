import os, json, subprocess, hashlib
from pathlib import Path
r=Path('/workspace/scratch/8d9a3890e6da/repo'); d=Path('/workspace/scratch/9c85f625932e/intake/hostdeps'); o=Path('/workspace/scratch/8d9a3890e6da/memory-research-host/memory'); o.mkdir(parents=True,exist_ok=True)
(o/'Injection.kt').write_text('package javax.inject\nannotation class Inject\nannotation class Singleton\n')
names=['MemoryInstructionPrecedence','MemorySimilarityFallback','MemoryModels','KnowledgeGraphEngine','MemoryRecallPolicy','MemoryGraphRecall','RecurringTopicLearning','MemoryLearning','MemoryMeaningPolicy','MemoryCapturePolicy','MemoryEligibility','MemoryGoldenEvaluation']
files=['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/'+n+'.kt' for n in names]+['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/TextTokenEstimate.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryRecallSafetyTest.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryMeaningBehaviorTest.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemorySelectionTest.kt']
cp=os.pathsep.join(str(p) for p in d.glob('*.jar') if not p.name.startswith('ktlint'))
compile=['java','-Xmx600m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(d/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(o/'classes'),str(o/'Injection.kt'),*[str(r/f) for f in files]]
c=subprocess.run(compile,capture_output=True,text=True); (o/'compile.log').write_text(c.stdout+c.stderr); print('compile',c.returncode,c.stdout+c.stderr)
receipt={'scope':'Whole production memory policies/models/selection/learning compiled; injectable annotations only stubbed. Exercises real selection and similarity fault policy, not Android FactVaultRepository persistence/dispatch or live embedding backends.','source_sha256':{f:hashlib.sha256((r/f).read_bytes()).hexdigest() for f in files},'compile_exit':c.returncode,'commands':[compile]}
if c.returncode==0:
 test=['java','-ea','-Xmx256m','-cp',str(o/'classes')+os.pathsep+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.rag.MemoryRecallSafetyTest','dev.chungjungsoo.gptmobile.data.rag.MemoryMeaningBehaviorTest','dev.chungjungsoo.gptmobile.data.rag.MemorySelectionTest']; t=subprocess.run(test,capture_output=True,text=True); (o/'test.log').write_text(t.stdout+t.stderr); print('test',t.returncode,t.stdout+t.stderr); receipt.update(test_exit=t.returncode,test_output=t.stdout+t.stderr);receipt['commands'].append(test)
(o/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
raise SystemExit(receipt.get('test_exit',c.returncode))
