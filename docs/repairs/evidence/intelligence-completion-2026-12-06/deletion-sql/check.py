from pathlib import Path
import hashlib,json,re,sqlite3
repo=Path('/workspace/scratch/8d9a3890e6da/repo');out=Path(__file__).parent
source=repo/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationInvocationDeletionSql.kt'
schema=repo/'app/schemas/dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2/54.json'
text=source.read_text()
sql={name:re.search(r'val '+name+r' = """(.*?)"""\.trimIndent\(\)',text,re.S).group(1) for name in ['anonymizePaid','deleteRemaining']}
entity=next(e for e in json.loads(schema.read_text())['database']['entities'] if e['tableName']=='model_invocations')
db=sqlite3.connect(':memory:')
db.execute(entity['createSql'].replace('${TABLE_NAME}','model_invocations'))
db.execute('CREATE TABLE agent_runs (run_id TEXT, chat_id INTEGER)')
db.executemany('INSERT INTO agent_runs VALUES (?,?)',[('owned-run',17),('other-run',170)])
columns=list(db.execute('PRAGMA table_info(model_invocations)'))
def seed(ident,parent,turn,cost):
 values={c[1]:('private-'+c[1] if c[2]=='TEXT' else 99) for c in columns}
 values.update(id=ident,parentRunId=parent,turnKey=turn,costMicros=cost,currency='USD',startedAt=1720000000123)
 db.execute('INSERT INTO model_invocations ('+','.join(values)+') VALUES ('+','.join('?' for _ in values)+')',list(values.values()))
for row in [('paid-owned','owned-run','17:first',12),('paid-ordinary','no-run-row','17:ordinary',23),('paid-child','owned-run','foreign-root',7),('unpaid-ordinary','no-run-row','17:unpaid',0),('other-chat','other-run','170:other',31),('unbound','unproven-parent','unproven-root',11)]:seed(*row)
for s in sql.values():db.execute(s,(17,17))
expected={'parentRunId':'','turnKey':'deleted','provider':'Deleted conversation','model':'','kind':'anonymous_cost','inputTokens':0,'outputTokens':0,'estimated':1,'durationMs':0,'assistInclusionVerified':0,'inputTokenSource':'estimated','outputTokenSource':'estimated','status':'COMPLETED','currency':'USD'}
rows=list(db.execute("SELECT * FROM model_invocations WHERE kind='anonymous_cost'"))
assert len(rows)==3
total=0
for values in rows:
 row=dict(zip([c[1] for c in columns],values))
 for field,value in row.items():
  if field=='id': assert re.fullmatch('deleted:[a-f0-9]{32}',value)
  elif field=='costMicros':total+=value
  elif field=='startedAt':assert value%86400000==0
  elif field in expected:assert value==expected[field],(field,value)
  else:assert value is None,(field,value)
assert total==42
assert not list(db.execute("SELECT id FROM model_invocations WHERE id IN ('paid-owned','paid-ordinary','paid-child','unpaid-ordinary')"))
assert list(db.execute("SELECT usageEvidenceJson FROM model_invocations WHERE id IN ('other-chat','unbound')"))==[('private-usageEvidenceJson',),('private-usageEvidenceJson',)]
before=list(db.execute('SELECT * FROM model_invocations ORDER BY id'))
for s in sql.values():db.execute(s,(17,17))
assert before==list(db.execute('SELECT * FROM model_invocations ORDER BY id'))
receipt={'result':'PASS','cases':['paid run-owned metadata erased and identity rotated','paid ordinary turn without agent_run retained only as daily cost','foreign-root child tied to deleted parent erased','unpaid ordinary row removed','similar chat prefix and unbound foreign root unchanged','second deletion idempotent'],'sqlite_version':sqlite3.sqlite_version,'source_sha256':{str(p.relative_to(repo)):hashlib.sha256(p.read_bytes()).hexdigest() for p in [source,schema]},'scope':'Exact production SQL extracted from Kotlin and executed against actual Room v54 model_invocations CREATE TABLE using Python SQLite. Android/Robolectric ownership integration remains hosted CI.'}
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
print(json.dumps(receipt,indent=2))
