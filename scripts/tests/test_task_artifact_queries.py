"""Execute the production artifact metadata queries against hostile SQLite ownership fixtures."""
import json
from pathlib import Path
import re
import sqlite3
import unittest


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/WorkspaceRecords.kt'


class TaskArtifactQueryTests(unittest.TestCase):
    def setUp(self):
        text = SOURCE.read_text()
        self.queries = {name: json.loads('"' + value + '"') for name, value in
                        re.findall(r'private const val (ARTIFACT_RECORDS|ARTIFACT_MESSAGES) = "([^\n]+)"', text)}
        self.assertEqual(2, len(self.queries))
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        self.db.row_factory = sqlite3.Row
        self.db.executescript('''
            CREATE TABLE chats_v2(chat_id INTEGER PRIMARY KEY,is_temporary INTEGER,privacy_mode_locked INTEGER);
            CREATE TABLE messages_v2(message_id INTEGER PRIMARY KEY,chat_id INTEGER,platform_type TEXT,
              linked_message_id INTEGER DEFAULT 0,current_run_id TEXT,ownership_fence INTEGER DEFAULT 0,
              active_revision_index INTEGER DEFAULT -1,created_at INTEGER DEFAULT 1,timestamp INTEGER DEFAULT 0,
              attachments TEXT DEFAULT '[]',content TEXT DEFAULT '');
            CREATE TABLE agent_runs(run_id TEXT PRIMARY KEY,chat_id INTEGER,user_message_id INTEGER,
              assistant_message_id INTEGER,ownership_fence INTEGER,status TEXT);
            CREATE TABLE workspace_records(id TEXT PRIMARY KEY,kind TEXT,title TEXT,chatId INTEGER,
              runId TEXT,updatedAt INTEGER,version INTEGER,payload TEXT);
            INSERT INTO chats_v2 VALUES(3,0,0),(4,0,0);
            INSERT INTO messages_v2(message_id,chat_id,platform_type,content) VALUES(10,3,NULL,'Original task'),(20,4,NULL,'Other task');
            INSERT INTO messages_v2(message_id,chat_id,platform_type,linked_message_id,current_run_id,ownership_fence,content)
              VALUES(11,3,'model',10,'run',7,'PRIVATE_RESPONSE_BODY');
            INSERT INTO agent_runs VALUES('run',3,10,11,7,'COMPLETED'),('foreign',4,20,21,1,'COMPLETED'),('wrong-task',3,20,12,1,'COMPLETED');
            INSERT INTO workspace_records VALUES('correct','github_checks','Saved checks',3,'run',1000,2,'PRIVATE_CHECKPOINT_BODY'),
              ('unassigned','evidence','Pinned source',3,NULL,1000,1,'PRIVATE_PIN'),
              ('foreign','github_checks','Foreign run',3,'foreign',1000,1,'SECRET'),
              ('wrong-task','github_checks','Cross-chat task',3,'wrong-task',1000,1,'SECRET'),
              ('unknown','github_checks','Missing run',3,'missing',1000,1,'SECRET'),
              ('global','memory_benchmark','Benchmark',NULL,NULL,1000,1,'GLOBAL'),
              ('configuration','exclusions','Settings',3,NULL,1000,1,'SETTINGS');
        ''')

    def rows(self, kind, **parameters):
        return [dict(row) for row in self.db.execute(self.queries[kind], {'chatId': 3, **parameters})]

    def test_record_projection_requires_original_chat_task_and_run(self):
        rows = self.rows('ARTIFACT_RECORDS')
        self.assertEqual({'correct', 'unassigned'}, {row['id'] for row in rows})
        self.assertEqual(10, next(row['taskMessageId'] for row in rows if row['id'] == 'correct'))
        self.assertIsNone(next(row['taskMessageId'] for row in rows if row['id'] == 'unassigned'))
        self.assertNotIn('PRIVATE_', json.dumps(rows))
        self.assertTrue(all('payload' not in row for row in rows))

    def test_privacy_lock_temporary_state_and_deletion_remove_all_metadata(self):
        for field in ('privacy_mode_locked', 'is_temporary'):
            self.db.execute('UPDATE chats_v2 SET ' + field + '=1 WHERE chat_id=3')
            self.assertEqual([], self.rows('ARTIFACT_RECORDS'))
            self.assertEqual([], self.rows('ARTIFACT_MESSAGES'))
            self.db.execute('UPDATE chats_v2 SET ' + field + '=0 WHERE chat_id=3')
        self.db.execute('DELETE FROM chats_v2 WHERE chat_id=3')
        self.assertEqual([], self.rows('ARTIFACT_RECORDS'))
        self.assertEqual([], self.rows('ARTIFACT_MESSAGES'))

    def test_replaced_message_owner_is_rejected_until_exact_fences_match(self):
        original = next(row for row in self.rows('ARTIFACT_MESSAGES') if row['messageId'] == 11)
        self.assertEqual((10, 7, 'run'), tuple(original[key] for key in ('taskMessageId', 'ownerFence', 'runId')))
        self.assertNotIn('PRIVATE_RESPONSE_BODY', json.dumps(original))
        self.db.execute('UPDATE messages_v2 SET ownership_fence=8 WHERE message_id=11')
        self.assertNotIn(11, [row['messageId'] for row in self.rows('ARTIFACT_MESSAGES')])
        self.db.execute("UPDATE agent_runs SET ownership_fence=8 WHERE run_id='run'")
        refreshed = next(row for row in self.rows('ARTIFACT_MESSAGES') if row['messageId'] == 11)
        self.assertEqual(8, refreshed['ownerFence'])

    def test_cross_chat_link_is_not_fabricated_into_a_task(self):
        self.db.execute("INSERT INTO messages_v2(message_id,chat_id,platform_type,linked_message_id,content) VALUES(12,3,'legacy',20,'Legacy response')")
        legacy = next(row for row in self.rows('ARTIFACT_MESSAGES') if row['messageId'] == 12)
        self.assertIsNone(legacy['taskMessageId'])

    def test_attachment_projection_has_a_hard_metadata_window(self):
        oversized = '[' + 'x' * 50000
        self.db.execute('UPDATE messages_v2 SET attachments=? WHERE message_id=11', (oversized,))
        row = next(row for row in self.rows('ARTIFACT_MESSAGES') if row['messageId'] == 11)
        self.assertEqual(len(oversized), row['attachmentsLength'])
        self.assertEqual(32769, len(row['attachmentsJson']))

    def test_direct_lookup_observes_current_revision_without_returning_another_record(self):
        lookup = self.queries['ARTIFACT_RECORDS'] + ' AND w.id=:id LIMIT 1'
        self.db.execute("UPDATE workspace_records SET version=3,updatedAt=2000 WHERE id='correct'")
        row = dict(self.db.execute(lookup, {'chatId': 3, 'id': 'correct'}).fetchone())
        self.assertEqual((3, 2000), (row['version'], row['updatedAt']))
        self.assertIsNone(self.db.execute(lookup, {'chatId': 4, 'id': 'correct'}).fetchone())


if __name__ == '__main__':
    unittest.main()
