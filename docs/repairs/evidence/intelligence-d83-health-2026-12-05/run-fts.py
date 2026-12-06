from pathlib import Path
import argparse, hashlib, json, subprocess

p=argparse.ArgumentParser();p.add_argument('--repo',type=Path,required=True);p.add_argument('--tools',type=Path,required=True);p.add_argument('--sqlite',type=Path,required=True);p.add_argument('--out',type=Path,required=True);p.add_argument('--source-ref');p.add_argument('--fixture',type=Path);a=p.parse_args()
repo=a.repo;root=Path(__file__).parent;out=a.out;out.mkdir(parents=True,exist_ok=True)
src=out/'sources';src.mkdir(exist_ok=True)
tools=a.tools;relative='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/knowledge/DocumentSearchIndex.kt'
raw=subprocess.check_output(['git','-C',str(repo),'show',a.source_ref+':'+relative]) if a.source_ref else (repo/relative).read_bytes()
(src/'DocumentSearchIndex.kt').write_bytes(raw)
ports={
'Database.kt':'''package dev.chungjungsoo.gptmobile.data.database
class ChatDatabaseV2(val openHelper: Helper)
class Helper(var writableDatabase: androidx.sqlite.db.SupportSQLiteDatabase)
''',
'Inject.kt':'''package javax.inject
annotation class Inject
annotation class Singleton
''',
'Cursor.kt':'''package android.database
open class SQLException(message:String, cause:Throwable?=null): RuntimeException(message,cause)
interface Cursor:AutoCloseable { fun moveToNext():Boolean; fun moveToFirst():Boolean; fun getString(index:Int):String; fun getLong(index:Int):Long }
''',
'SQLite.kt':'''package androidx.sqlite.db
class SimpleSQLiteQuery(val sql:String,val bindArgs:Array<out Any?>)
interface SupportSQLiteDatabase { fun query(sql:String):android.database.Cursor; fun query(query:SimpleSQLiteQuery):android.database.Cursor; fun execSQL(sql:String); fun beginTransaction();fun setTransactionSuccessful();fun endTransaction();fun inTransaction():Boolean }
'''
}
if 'DocumentSearchCandidates' in raw.decode():
 dto=(repo/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/knowledge/DocumentRecallPacket.kt').read_text()
 ports['SearchResult.kt']='package dev.chungjungsoo.gptmobile.data.knowledge\n'+dto[dto.index('enum class DocumentSearchAvailability'):dto.index('data class DocumentRange')]
for name,value in ports.items():(src/name).write_text(value)
fixture=a.fixture or root/'FtsPhysicalSchemaHostTest.kt'
(src/'FtsPhysicalSchemaHostTest.kt').write_bytes(fixture.read_bytes())
jars=[j for j in tools.glob('*.jar') if not any(x in j.name for x in ('ktlint', 'build-tools-api', 'daemon'))]+[a.sqlite]
cp=':'.join(map(str,jars));compile=['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(out/'tests.jar')]+list(map(str,src.glob('*.kt')))
r=subprocess.run(compile,capture_output=True,text=True);(out/'compile.log').write_text(r.stdout+r.stderr)
cmd=['java','-Xmx256m','-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.knowledge.FtsPhysicalSchemaHostTest']
t=subprocess.run(cmd,capture_output=True,text=True) if not r.returncode else None
output=t.stdout+t.stderr if t else r.stdout+r.stderr;(out/'junit.log').write_text(output);print(output)
(out/'receipt.json').write_text(json.dumps({'scope':'Whole production DocumentSearchIndex, real SQLite JDBC FTS4/SQL/triggers. Explicit host Android cursor and transaction adapter; no Android Room, SQLCipher, UI, or handset qualification. Tests use common public candidates API against unchanged old and new source.','source_ref':a.source_ref,'source':relative,'source_sha256':hashlib.sha256(raw).hexdigest(),'test_sha256':hashlib.sha256(fixture.read_bytes()).hexdigest(),'harness_sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),'compile':compile,'test':cmd,'compile_exit':r.returncode,'test_exit':t.returncode if t else None,'jars':[{'artifact':str(j),'sha256':hashlib.sha256(j.read_bytes()).hexdigest()} for j in jars],'ports':{n:hashlib.sha256(v.encode()).hexdigest() for n,v in ports.items()}},indent=2)+'\n')
raise SystemExit(r.returncode or (t.returncode if t else 1))
